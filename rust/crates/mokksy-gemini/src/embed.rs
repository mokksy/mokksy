//! `embedContent`, `batchEmbedContents` and `predict`.
use mokksy_core::plan::Plan;
use mokksy_core::registry::{Field, Fields};
use mokksy_core::request::Request;
use mokksy_core::spec::embeddings_of;
use serde_json::{json, Value};

pub const FIELDS: Fields = &[("embeddings", Field::Array)];

pub fn encode(spec: &Value, req: &Request, _id: u64) -> Result<Plan, String> {
    let rows: Vec<Value> =
        embeddings_of(spec, "gemini.embed")?.iter().map(|values| json!({"values": values})).collect();
    let first = rows.first().ok_or("gemini.embed needs at least one vector in `embeddings`")?;
    // the body tells the route: only `batchEmbedContents` has `requests`, only `predict` has `instances`
    let body = if req.json()["requests"].is_array() {
        json!({"embeddings": rows})
    } else if req.json()["instances"].is_array() {
        let predictions: Vec<Value> = rows.iter().map(|row| json!({"embeddings": row})).collect();
        json!({"predictions": predictions})
    } else {
        json!({"embedding": first})
    };
    Ok(Plan::json(200, &body))
}
