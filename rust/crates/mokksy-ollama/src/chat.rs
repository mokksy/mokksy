//! `POST /api/chat`, buffered and streamed as NDJSON.
use mokksy_core::plan::Plan;
use mokksy_core::registry::{Field, Fields};
use mokksy_core::request::Request;
use mokksy_core::spec::{given_tool_calls, optional_chunks, optional_text, ToolCall};
use serde_json::{json, Value};

use crate::{last_line, line};

pub const FIELDS: Fields =
    &[("text", Field::Str), ("toolCalls", Field::Array), ("finishReason", Field::Str), ("model", Field::Str)];
pub const STREAM_FIELDS: Fields =
    &[("chunks", Field::Array), ("toolCalls", Field::Array), ("finishReason", Field::Str), ("model", Field::Str)];

pub fn buffered(spec: &Value, req: &Request, _id: u64) -> Result<Plan, String> {
    let calls = given_tool_calls(spec)?;
    let text = optional_text(spec, &calls, "ollama.chat")?.unwrap_or("");
    Ok(Plan::json(200, &last_line(spec, req.json(), "message", message(text, &calls), text)))
}

pub fn stream(spec: &Value, req: &Request, _id: u64) -> Result<Plan, String> {
    let calls = given_tool_calls(spec)?;
    let chunks = optional_chunks(spec, &calls)?;
    let line = |text: &str, calls: &[ToolCall]| line(spec, req.json(), "message", message(text, calls));

    let mut lines = vec![line("", &[])];
    lines.extend(chunks.iter().map(|c| line(c, &[])));
    if !calls.is_empty() {
        lines.push(line("", &calls));
    }
    lines.push(last_line(spec, req.json(), "message", message("", &[]), &chunks.concat()));
    Ok(Plan::lines(lines.iter().map(Value::to_string).collect()))
}

fn message(text: &str, calls: &[ToolCall]) -> Value {
    let mut message = json!({"role": "assistant", "content": text});
    if !calls.is_empty() {
        message["tool_calls"] = calls.iter().enumerate().map(tool_call).collect();
    }
    message
}

/// The `id` is sent only if the stub sets it.
fn tool_call((index, call): (usize, &ToolCall)) -> Value {
    let mut out = json!({"function": {"index": index, "name": call.name, "arguments": call.arguments}});
    if let Some(id) = &call.id {
        out["id"] = json!(id);
    }
    out
}
