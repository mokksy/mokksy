//! Extension point. A *provider* is a module that registers named response encoders
//! (e.g. `"openai.chat.stream"`). Encoders turn the stub's `respond` spec + the request
//! into a [`Plan`]; the engine owns all timing, framing and I/O, so providers never sleep.
use crate::plan::Plan;
use serde_json::Value;
use std::collections::HashMap;

/// `spec` is the stub's `respond` object, `req` the parsed request JSON, `id` a unique counter.
pub type Encoder = fn(spec: &Value, req: &Value, id: u64) -> Result<Plan, String>;

/// JSON type of a `respond` field.
#[derive(Clone, Copy, Debug)]
pub enum Field {
    Str,
    Int,
    Bool,
    Array,
    Any,
}

/// The fields a kind reads, besides the ones every kind accepts.
pub type Fields = &'static [(&'static str, Field)];

/// Fields the server itself reads, so every kind accepts them.
const COMMON_FIELDS: [&str; 4] = ["kind", "delayMs", "chunkDelayMs", "headers"];

#[derive(Default)]
pub struct Registry(HashMap<&'static str, (Encoder, Option<Fields>)>);

impl Registry {
    /// Adds an encoder that accepts any `respond` fields.
    pub fn add(&mut self, kind: &'static str, encoder: Encoder) -> &mut Self {
        self.0.insert(kind, (encoder, None));
        self
    }

    /// Adds an encoder whose stubs are rejected if they set a field not listed here, or one of the wrong type.
    pub fn add_checked(&mut self, kind: &'static str, fields: Fields, encoder: Encoder) -> &mut Self {
        self.0.insert(kind, (encoder, Some(fields)));
        self
    }

    pub fn get(&self, kind: &str) -> Option<Encoder> {
        self.0.get(kind).map(|entry| entry.0)
    }

    /// Validates the names and types of the fields of a `respond` object. `null` counts as absent.
    pub fn check_fields(&self, kind: &str, spec: &Value) -> Result<(), String> {
        let Some((_, Some(fields))) = self.0.get(kind) else { return Ok(()) };
        for (name, value) in spec.as_object().into_iter().flatten() {
            if value.is_null() || COMMON_FIELDS.contains(&name.as_str()) {
                continue;
            }
            let Some((_, field)) = fields.iter().find(|f| f.0 == name) else {
                let known: Vec<_> = fields.iter().map(|f| f.0).chain(COMMON_FIELDS).collect();
                return Err(format!("unknown field `{name}`, expected one of `{}`", known.join("`, `")));
            };
            let (ok, wanted) = match field {
                Field::Str => (value.is_string(), "a string"),
                Field::Int => (value.is_i64() || value.is_u64(), "an integer"),
                Field::Bool => (value.is_boolean(), "true or false"),
                Field::Array => (value.is_array(), "an array"),
                Field::Any => (true, ""),
            };
            if !ok {
                return Err(format!("`{name}` must be {wanted}, got {value}"));
            }
        }
        Ok(())
    }

    /// Registry with the provider-neutral encoders (`raw`, `sse`). Providers add themselves via `register`.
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
}
