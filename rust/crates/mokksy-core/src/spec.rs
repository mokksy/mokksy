//! Accessors and builders shared by providers when reading a `respond` spec.
use serde_json::Value;

/// Fails unless `item` is an object with no keys besides `allowed`; `what` names it in the error.
pub fn check_keys(item: &Value, allowed: &[&str], what: &str) -> Result<(), String> {
    let object = item.as_object().ok_or_else(|| format!("{what} must be an object, got {item}"))?;
    match object.keys().find(|k| !allowed.contains(&k.as_str())) {
        Some(k) => Err(format!("unknown field `{k}` in {what}, expected one of `{}`", allowed.join("`, `"))),
        None => Ok(()),
    }
}

/// Fails if an SSE event name holds a line break, which would end the `event:` field and start a forged one.
pub fn check_event(event: &str) -> Result<(), String> {
    match event.contains(['\n', '\r']) {
        true => Err(format!("`event` must not contain a line break, got {event:?}")),
        false => Ok(()),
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

/// Mock token count: whitespace-separated words.
pub fn tokens(text: &str) -> u64 {
    text.split_whitespace().count() as u64
}

pub fn str_of<'a>(spec: &'a Value, key: &str) -> Option<&'a str> {
    spec.get(key).and_then(Value::as_str)
}

/// The optional `text` of a buffered reply, which needs text or a tool call; `kind` names the encoder in the error.
pub fn optional_text<'a, T>(spec: &'a Value, calls: &[T], kind: &str) -> Result<Option<&'a str>, String> {
    match str_of(spec, "text") {
        None if calls.is_empty() => Err(format!("{kind} needs `text` or `toolCalls`")),
        text => Ok(text),
    }
}

/// The required `chunks` array of a streaming reply; it may be empty, but not missing.
pub fn chunks_of(spec: &Value) -> Result<Vec<String>, String> {
    let chunks = spec.get("chunks").and_then(Value::as_array).ok_or("streaming replies need `chunks`")?;
    chunks.iter().map(|c| c.as_str().map(String::from).ok_or_else(|| "`chunks` must be strings".into())).collect()
}

/// [`chunks_of`], except that a reply with tool calls may leave `chunks` out.
pub fn optional_chunks(spec: &Value, calls: &[ToolCall]) -> Result<Vec<String>, String> {
    if spec.get("chunks").is_none() && !calls.is_empty() {
        return Ok(Vec::new());
    }
    chunks_of(spec)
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
