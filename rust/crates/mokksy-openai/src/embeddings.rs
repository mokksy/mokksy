//! `POST /v1/embeddings`.
use base64::{engine::general_purpose::STANDARD, Engine};
use mokksy_core::plan::Plan;
use mokksy_core::registry::{Field, Fields};
use mokksy_core::request::Request;
use mokksy_core::spec::model_of;
use serde_json::{json, Value};

pub const FIELDS: Fields = &[("embeddings", Field::Array), ("model", Field::Str)];

pub fn encode(spec: &Value, req: &Request, _id: u64) -> Result<Plan, String> {
    let rows = spec.get("embeddings").and_then(Value::as_array).ok_or("openai.embeddings needs `embeddings`")?;
    // like the real API: `base64` (the SDKs' default) is little-endian f32 bytes, anything else float arrays
    let base64 = req.json()["encoding_format"] == "base64";
    let data = rows
        .iter()
        .enumerate()
        .map(|(i, row)| Ok(json!({"object": "embedding", "index": i, "embedding": vector(i, row, base64)?})))
        .collect::<Result<Vec<Value>, String>>()?;
    let n = rows.len();
    let body = json!({"object": "list", "data": data, "model": model_of(spec, req.json()),
        "usage": {"prompt_tokens": n, "total_tokens": n}});
    Ok(Plan::json(200, &body))
}

/// The `i`th embedding, validated: the floats as given, or their `base64` encoding.
fn vector(i: usize, row: &Value, base64: bool) -> Result<Value, String> {
    let invalid = || format!("embedding {i} must be an array of finite f32 numbers");
    let bytes = row
        .as_array()
        .ok_or_else(invalid)?
        .iter()
        .map(|v| v.as_f64().map(|n| n as f32).filter(|n| n.is_finite()).map(f32::to_le_bytes).ok_or_else(invalid))
        .collect::<Result<Vec<_>, _>>()?;
    Ok(if base64 { json!(STANDARD.encode(bytes.concat())) } else { row.clone() })
}
