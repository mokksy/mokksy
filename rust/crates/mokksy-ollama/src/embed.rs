//! `POST /api/embed`.
use mokksy_core::plan::Plan;
use mokksy_core::registry::{Field, Fields};
use mokksy_core::request::Request;
use mokksy_core::spec::{embeddings_of, model_of};
use serde_json::{json, Value};

pub const FIELDS: Fields = &[("embeddings", Field::Array), ("model", Field::Str)];

pub fn encode(spec: &Value, req: &Request, _id: u64) -> Result<Plan, String> {
    let body = json!({"model": model_of(spec, req.json()), "embeddings": embeddings_of(spec, "ollama.embed")?,
        "total_duration": 1, "load_duration": 1, "prompt_eval_count": 1});
    Ok(Plan::json(200, &body))
}
