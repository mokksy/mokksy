//! Accessors and builders shared by providers when reading a `reply` spec.
use crate::registry::{Field, Fields};
use serde_json::Value;

/// Fails unless `item` is an object with no keys besides `allowed`; `what` names it in the error.
pub fn check_keys(item: &Value, allowed: &[&str], what: &str) -> Result<(), String> {
    let object = item.as_object().ok_or_else(|| format!("{what} must be an object, got {item}"))?;
    match object.keys().find(|k| !allowed.contains(&k.as_str())) {
        Some(k) => Err(format!("unknown field `{k}` in {what}, expected one of `{}`", allowed.join("`, `"))),
        None => Ok(()),
    }
}

/// Fails if a single-line SSE field holds a line break, which would end the field and start a forged one.
pub(crate) fn check_line(field: &str, value: &str) -> Result<(), String> {
    match value.contains(['\n', '\r']) {
        true => Err(format!("`{field}` must not contain a line break, got {value:?}")),
        false => Ok(()),
    }
}

/// A tool call the mocked model asks for.
#[derive(Debug)]
pub struct ToolCall {
    /// `None` only from [`given_tool_calls`], when the stub leaves it out.
    pub id: Option<String>,
    pub name: String,
    /// A JSON object.
    pub arguments: Value,
}

/// The optional `toolCalls` array: `[{name, arguments?, id?}]`, with the ids the stub sets.
pub fn given_tool_calls(spec: &Value) -> Result<Vec<ToolCall>, String> {
    let calls = spec.get("toolCalls").and_then(Value::as_array);
    calls
        .into_iter()
        .flatten()
        .map(|call| {
            check_keys(call, &["id", "name", "arguments"], "a tool call")?;
            let name = str_of(call, "name").ok_or("a tool call needs a `name`")?;
            let arguments = call.get("arguments").cloned().unwrap_or_else(|| serde_json::json!({}));
            if !arguments.is_object() {
                return Err(format!("tool call `arguments` must be a JSON object, got {arguments}"));
            }
            let id = match call.get("id") {
                None | Some(Value::Null) => None,
                Some(Value::String(id)) => Some(id.clone()),
                Some(_) => return Err("tool call `id` must be a string".into()),
            };
            Ok(ToolCall { id, name: name.into(), arguments })
        })
        .collect()
}

/// [`given_tool_calls`], for APIs that always send an id: a missing one becomes `{prefix}_{response}_{index}`.
pub fn tool_calls_of(spec: &Value, prefix: &str, response: u64) -> Result<Vec<ToolCall>, String> {
    let mut calls = given_tool_calls(spec)?;
    for (i, call) in calls.iter_mut().enumerate() {
        call.id.get_or_insert_with(|| format!("{prefix}_{response}_{i}"));
    }
    Ok(calls)
}

/// The required `embeddings` rows, each an array of numbers; `kind` names the encoder in the error.
pub fn embeddings_of<'a>(spec: &'a Value, kind: &str) -> Result<&'a [Value], String> {
    let rows = spec.get("embeddings").and_then(Value::as_array).ok_or_else(|| format!("{kind} needs `embeddings`"))?;
    match rows.iter().find(|row| !row.as_array().is_some_and(|r| r.iter().all(Value::is_number))) {
        Some(row) => Err(format!("an embedding must be an array of numbers, got {row}")),
        None => Ok(rows),
    }
}

/// The fields of the provider error kinds (`*.error`); one whose errors have no type drops the last.
pub const ERROR_FIELDS: Fields = &[("status", Field::UInt), ("message", Field::Str), ("type", Field::Str)];

/// The required `status` (400 to 599) and `message`, and the optional `type`, of an error reply.
pub fn error_of<'a>(spec: &'a Value, kind: &str) -> Result<(u16, &'a str, Option<&'a str>), String> {
    let status = spec.get("status").and_then(Value::as_u64).and_then(|s| u16::try_from(s).ok());
    let status = status.filter(|s| (400..600).contains(s));
    let status = status.ok_or_else(|| format!("{kind} needs a `status` from 400 to 599"))?;
    let message = str_of(spec, "message").ok_or_else(|| format!("{kind} needs `message`"))?;
    Ok((status, message, str_of(spec, "type")))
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

/// RFC 3339 UTC timestamp from epoch seconds (civil-from-days, no date dependency).
pub fn rfc3339(secs: u64) -> String {
    let (days, rem) = ((secs / 86_400) as i64, secs % 86_400);
    let z = days + 719_468;
    let era = z.div_euclid(146_097);
    let doe = z.rem_euclid(146_097);
    let yoe = (doe - doe / 1_460 + doe / 36_524 - doe / 146_096) / 365;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    let y = yoe + era * 400 + (m <= 2) as i64;
    format!("{y:04}-{m:02}-{d:02}T{:02}:{:02}:{:02}Z", rem / 3600, rem % 3600 / 60, rem % 60)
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
    #[test]
    fn rfc3339_known_dates() {
        assert_eq!(super::rfc3339(0), "1970-01-01T00:00:00Z");
        assert_eq!(super::rfc3339(1_709_210_096), "2024-02-29T12:34:56Z");
    }
}
