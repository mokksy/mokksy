//! Extension point. A *provider* is a module that registers named response encoders
//! (e.g. `"openai.chat.stream"`). Encoders turn the stub's `reply` spec + the request
//! into a [`Plan`]; the engine owns all timing, framing and I/O, so providers never sleep.
use crate::plan::Plan;
use crate::request::Request;
use serde_json::Value;
use std::collections::HashMap;

/// `spec` is the stub's `reply` object, `req` the whole request (method, path, headers, query, parsed body),
/// `id` a unique counter.
pub type Encoder = fn(spec: &Value, req: &Request, id: u64) -> Result<Plan, String>;

/// Decodes a recognized request body into the value seen by body matchers and encoders.
/// Return `None` for formats the decoder does not handle. The raw body stays available as `Request::text`.
pub type BodyDecoder = fn(&str) -> Option<Value>;

/// JSON type of a `reply` field.
#[derive(Clone, Copy, Debug)]
pub enum Field {
    Str,
    Int,
    /// A non-negative integer (published as `integer`).
    UInt,
    Bool,
    Array,
    Object,
    Any,
}

/// The fields a kind reads, besides the ones every kind accepts.
pub type Fields = &'static [(&'static str, Field)];

/// Fields the server itself reads, so every kind accepts them.
pub const COMMON_FIELDS: Fields =
    &[("kind", Field::Str), ("delayMs", Field::UInt), ("chunkDelayMs", Field::UInt), ("headers", Field::Object)];

#[derive(Default)]
pub struct Registry {
    kinds: HashMap<&'static str, (Encoder, Option<Fields>)>,
    body_decoders: Vec<BodyDecoder>,
    /// Published values of fields a stub leaves out, by kind, then field.
    defaults: HashMap<&'static str, HashMap<&'static str, Value>>,
}

impl Registry {
    /// Adds a body decoder. The first registered decoder that recognizes a body supplies its parsed value.
    pub fn add_body_decoder(&mut self, decoder: BodyDecoder) -> &mut Self {
        self.body_decoders.push(decoder);
        self
    }

    /// Tries the configured decoders before the server's standard body parsing.
    pub fn decode_body(&self, text: &str) -> Option<Value> {
        self.body_decoders.iter().find_map(|decode| decode(text))
    }

    /// Adds an encoder that accepts any `reply` fields.
    pub fn add(&mut self, kind: &'static str, encoder: Encoder) -> &mut Self {
        // a replaced kind starts without the old encoder's defaults
        self.defaults.remove(kind);
        self.kinds.insert(kind, (encoder, None));
        self
    }

    /// Adds an encoder whose stubs are rejected if they set a field not listed here, or one of the wrong type.
    pub fn add_checked(&mut self, kind: &'static str, fields: Fields, encoder: Encoder) -> &mut Self {
        debug_assert!(
            !fields.iter().any(|f| COMMON_FIELDS.iter().any(|c| c.0 == f.0)),
            "{kind} redeclares a common field"
        );
        // a replaced kind starts without the old encoder's defaults
        self.defaults.remove(kind);
        self.kinds.insert(kind, (encoder, Some(fields)));
        self
    }

    /// Publishes the value `kind` uses when a stub leaves `field` out, on `GET /__mokksy/kinds`.
    /// Declare it next to the encoder that applies it, and only when it is fixed.
    ///
    /// ```
    /// # use mokksy_core::{plan::Plan, registry::{Field, Registry}};
    /// let mut r = Registry::default();
    /// r.add_checked("demo", &[("tone", Field::Str)], |_, _, _| Ok(Plan::sse(vec![])))
    ///     .default_value("demo", "tone", serde_json::json!("calm"));
    /// assert_eq!(r.default_of("demo", "tone"), Some(serde_json::json!("calm")));
    /// ```
    pub fn default_value(&mut self, kind: &'static str, field: &'static str, value: Value) -> &mut Self {
        debug_assert!(
            self.kinds.get(kind).and_then(|e| e.1).is_some_and(|fields| fields.iter().any(|f| f.0 == field)),
            "{kind} does not declare `{field}`"
        );
        self.defaults.entry(kind).or_default().insert(field, value);
        self
    }

    /// The value `kind` uses for `field` when a stub leaves it out, if that is a fixed value.
    pub fn default_of(&self, kind: &str, field: &str) -> Option<Value> {
        match field {
            "delayMs" | "chunkDelayMs" => Some(Value::from(0)),
            "headers" => Some(Value::Object(Default::default())),
            _ => self.defaults.get(kind)?.get(field).cloned(),
        }
    }

    pub fn get(&self, kind: &str) -> Option<Encoder> {
        self.kinds.get(kind).map(|entry| entry.0)
    }

    /// Registered kinds sorted by name, with the fields each reads (`None`: any field is accepted).
    pub fn kinds(&self) -> impl Iterator<Item = (&'static str, Option<Fields>)> {
        let mut kinds: Vec<_> = self.kinds.iter().map(|(kind, entry)| (*kind, entry.1)).collect();
        kinds.sort_by_key(|k| k.0);
        kinds.into_iter()
    }

    /// Validates the names and types of the fields of a `reply` object. `null` counts as absent.
    pub fn check_fields(&self, kind: &str, spec: &Value) -> Result<(), String> {
        // unchecked kinds accept unknown fields, but a common field still has its type
        let fields = self.kinds.get(kind).and_then(|entry| entry.1);
        for (name, value) in spec.as_object().into_iter().flatten() {
            if value.is_null() {
                continue;
            }
            let Some((_, field)) = fields.into_iter().flatten().chain(COMMON_FIELDS).find(|f| f.0 == name) else {
                if fields.is_none() {
                    continue;
                }
                let known: Vec<_> =
                    fields.into_iter().flatten().map(|f| f.0).chain(COMMON_FIELDS.iter().map(|f| f.0)).collect();
                return Err(format!("unknown field `{name}`, expected one of `{}`", known.join("`, `")));
            };
            let (ok, wanted) = match field {
                Field::Str => (value.is_string(), "a string"),
                Field::Int => (value.is_i64() || value.is_u64(), "an integer"),
                Field::UInt => (value.is_u64(), "a non-negative integer"),
                Field::Bool => (value.is_boolean(), "true or false"),
                Field::Array => (value.is_array(), "an array"),
                Field::Object => (value.is_object(), "an object"),
                Field::Any => (true, ""),
            };
            if !ok {
                return Err(format!("`{name}` must be {wanted}, got {value}"));
            }
        }
        Ok(())
    }

    /// Registry with the provider-neutral encoders (`raw`, `stream`, `live`, WebSocket). Providers add themselves via `register`.
    pub fn core() -> Self {
        let mut r = Self::default();
        crate::builtin::register(&mut r);
        r
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn custom_provider_plugs_in() {
        let mut r = Registry::core();
        assert!(r.get("gemini.generate").is_none());
        r.add("gemini.generate", |_, _, _| Ok(Plan::sse(vec![])));
        assert!(r.get("gemini.generate").is_some() && r.get("raw").is_some());
    }

    #[test]
    fn unchecked_kind_types_common_fields_but_accepts_unknown_ones() {
        // [SRV-26]
        let mut r = Registry::core();
        r.add("loose", |_, _, _| Ok(Plan::sse(vec![])));
        assert!(r.check_fields("loose", &serde_json::json!({"anything": 1, "headers": {}})).is_ok());
        assert!(r.check_fields("loose", &serde_json::json!({"headers": "x"})).is_err());
        assert!(r.check_fields("loose", &serde_json::json!({"delayMs": -1})).is_err());
    }

    #[test]
    fn encoders_see_the_whole_request() {
        // [SRV-135]
        let mut r = Registry::core();
        r.add("echo", |_, req, _| Ok(Plan::json(200, &serde_json::json!({"path": req.path, "x": req.headers["x-a"]}))));
        let req = Request { path: "/p".into(), headers: [("x-a".into(), "1".into())].into(), ..Default::default() };
        let Plan::Body { body, .. } = r.get("echo").unwrap()(&serde_json::json!({}), &req, 0).unwrap() else {
            panic!("expected a body")
        };
        assert_eq!(serde_json::from_slice::<Value>(&body).unwrap(), serde_json::json!({"path": "/p", "x": "1"}));
    }
}
