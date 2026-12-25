//! `POST /api/generate`, buffered and streamed as NDJSON.
use mokksy_core::plan::Plan;
use mokksy_core::registry::{Field, Fields};
use mokksy_core::request::Request;
use mokksy_core::spec::{chunks_of, str_of};
use serde_json::{json, Value};

use crate::{last_line, line};

pub const FIELDS: Fields = &[("text", Field::Str), ("finishReason", Field::Str), ("model", Field::Str)];
pub const STREAM_FIELDS: Fields = &[("chunks", Field::Array), ("finishReason", Field::Str), ("model", Field::Str)];

pub fn buffered(spec: &Value, req: &Request, _id: u64) -> Result<Plan, String> {
    let text = str_of(spec, "text").ok_or("ollama.generate needs `text`")?;
    Ok(Plan::json(200, &last_line(spec, req.json(), "response", json!(text), text)))
}

pub fn stream(spec: &Value, req: &Request, _id: u64) -> Result<Plan, String> {
    let chunks = chunks_of(spec)?;
    let line = |text: &str| line(spec, req.json(), "response", json!(text));

    let mut lines = vec![line("")];
    lines.extend(chunks.iter().map(|c| line(c)));
    let mut last = last_line(spec, req.json(), "response", json!(""), &chunks.concat());
    last["context"] = json!([1, 2, 3]);
    lines.push(last);
    Ok(Plan::lines(lines.iter().map(Value::to_string).collect()))
}
