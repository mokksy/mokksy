//! Extension point. A *provider* is a module that registers named response encoders
//! (e.g. `"openai.chat.stream"`). Encoders turn the stub's `respond` spec + the request
//! into a [`Plan`]; the engine owns all timing, framing and I/O, so providers never sleep.
use serde_json::Value;
use std::collections::HashMap;

pub type Frame = (Option<String>, String);

/// How chunks are put on the wire.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Framing {
    /// `text/event-stream`: `event:`/`data:` frames.
    Sse,
    /// `application/x-ndjson`: the data followed by a newline.
    Lines,
    /// `application/octet-stream`: the data as is.
    Raw,
}

impl Framing {
    pub fn content_type(self) -> &'static str {
        match self {
            Framing::Sse => "text/event-stream",
            Framing::Lines => "application/x-ndjson",
            Framing::Raw => "application/octet-stream",
        }
    }

    pub fn parse(name: &str) -> Option<Self> {
        match name {
            "sse" => Some(Framing::Sse),
            "ndjson" | "lines" => Some(Framing::Lines),
            "raw" => Some(Framing::Raw),
            _ => None,
        }
    }
}

/// One scripted action of a stream, performed after its own delay.
pub enum Step {
    /// Send a frame; an error is just a frame the script marks as one (SSE `event: error` by default).
    Chunk { delay_ms: u64, frame: Frame },
    /// Drop the connection mid-body, so the client sees a transport failure instead of a clean end.
    Abort { delay_ms: u64 },
}

/// What to send back, independent of delays.
pub enum Plan {
    Body {
        status: u16,
        content_type: String,
        body: String,
    },
    /// Server-sent events: `(event name, data)` frames.
    Sse(Vec<Frame>),
    /// Newline-delimited JSON (`application/x-ndjson`), one line per element.
    Lines(Vec<String>),
    /// A script of chunks, errors and aborts, each with its own delay.
    Script {
        framing: Framing,
        steps: Vec<Step>,
    },
    /// Hold the connection open; chunks arrive later through the admin API (`/__mokksy/streams`).
    Live {
        framing: Framing,
    },
}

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

/// Fails unless `item` is an object with no keys besides `allowed`; `what` names it in the error.
pub fn check_keys(item: &Value, allowed: &[&str], what: &str) -> Result<(), String> {
    let object = item.as_object().ok_or_else(|| format!("{what} must be an object, got {item}"))?;
    match object.keys().find(|k| !allowed.contains(&k.as_str())) {
        Some(k) => Err(format!("unknown field `{k}` in {what}, expected one of `{}`", allowed.join("`, `"))),
        None => Ok(()),
    }
}

/// A tool call the mocked model asks for.
#[derive(Debug)]
pub struct ToolCall {
    pub id: String,
    pub name: String,
    /// A JSON object.
    pub arguments: Value,
}

/// The optional `toolCalls` array: `[{name, arguments?, id?}]`. A missing id becomes `{prefix}_{response}_{index}`.
pub fn tool_calls_of(spec: &Value, prefix: &str, response: u64) -> Result<Vec<ToolCall>, String> {
    let calls = spec.get("toolCalls").and_then(Value::as_array);
    calls
        .into_iter()
        .flatten()
        .enumerate()
        .map(|(i, call)| {
            check_keys(call, &["id", "name", "arguments"], "a tool call")?;
            let name = str_of(call, "name").ok_or("a tool call needs a `name`")?;
            let arguments = call.get("arguments").cloned().unwrap_or_else(|| serde_json::json!({}));
            if !arguments.is_object() {
                return Err(format!("tool call `arguments` must be a JSON object, got {arguments}"));
            }
            let id = str_of(call, "id").map_or_else(|| format!("{prefix}_{response}_{i}"), String::from);
            Ok(ToolCall { id, name: name.into(), arguments })
        })
        .collect()
}

// Spec accessors shared by providers.
pub fn str_of<'a>(spec: &'a Value, key: &str) -> Option<&'a str> {
    spec.get(key).and_then(Value::as_str)
}

/// The required `chunks` array of a streaming reply; it may be empty, but not missing.
pub fn chunks_of(spec: &Value) -> Result<Vec<String>, String> {
    let chunks = spec.get("chunks").and_then(Value::as_array).ok_or("streaming replies need `chunks`")?;
    chunks.iter().map(|c| c.as_str().map(String::from).ok_or_else(|| "`chunks` must be strings".into())).collect()
}

pub fn model_of(spec: &Value, req: &Value) -> String {
    str_of(spec, "model").or_else(|| str_of(req, "model")).unwrap_or("mock-model").into()
}

pub fn now() -> u64 {
    std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map_or(0, |d| d.as_secs())
}

/// JSON-RPC 2.0 envelope that echoes the request `id` (null when absent); `key` is `result` or `error`.
pub fn jsonrpc(req: &Value, key: &str, payload: Value) -> Value {
    serde_json::json!({"jsonrpc": "2.0", "id": req.get("id").cloned().unwrap_or(Value::Null), key: payload})
}

/// JSON-RPC error object from a `{code?, message, data?}` spec; `kind` names the encoder in the error message.
pub fn rpc_error(spec: &Value, kind: &str) -> Result<Value, String> {
    let message = str_of(spec, "message").ok_or_else(|| format!("{kind} needs `message`"))?;
    let code = spec.get("code").and_then(Value::as_i64).unwrap_or(-32603);
    let mut error = serde_json::json!({"code": code, "message": message});
    if let Some(data) = spec.get("data") {
        error["data"] = data.clone();
    }
    Ok(error)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn custom_provider_plugs_in() {
        let mut r = Registry::core();
        assert!(r.get("gemini.generate").is_none());
        r.add("gemini.generate", |_, _, _| Ok(Plan::Sse(vec![])));
        assert!(r.get("gemini.generate").is_some() && r.get("raw").is_some());
    }
}
