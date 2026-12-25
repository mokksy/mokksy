//! `POST /v1/moderations`.
use mokksy_core::plan::Plan;
use mokksy_core::registry::{Field, Fields};
use mokksy_core::request::Request;
use mokksy_core::spec::{check_keys, model_of, str_of};
use serde_json::{json, Value};

pub const FIELDS: Fields = &[("flagged", Field::Bool), ("categories", Field::Array), ("model", Field::Str)];

const CATEGORIES: [&str; 13] = [
    "hate",
    "hate/threatening",
    "harassment",
    "harassment/threatening",
    "illicit",
    "illicit/violent",
    "self-harm",
    "self-harm/intent",
    "self-harm/instructions",
    "sexual",
    "sexual/minors",
    "violence",
    "violence/graphic",
];

/// Every category is reported; the ones in the stub's `categories` are the flagged ones.
pub fn encode(spec: &Value, req: &Request, id: u64) -> Result<Plan, String> {
    let given = spec.get("categories").and_then(Value::as_array).map(Vec::as_slice).unwrap_or_default();
    for category in given {
        check_keys(category, &["name", "score", "inputTypes"], "a moderation category")?;
        if !str_of(category, "name").is_some_and(|n| CATEGORIES.contains(&n)) {
            return Err(format!("unknown moderation category in {category}"));
        }
    }
    let (mut flags, mut scores, mut types) = (json!({}), json!({}), json!({}));
    for name in CATEGORIES {
        let category = given.iter().find(|c| str_of(c, "name") == Some(name));
        let field = |key| category.and_then(|c| c.get(key)).cloned();
        let default_type = if name == "violence/graphic" { "image" } else { "text" };
        flags[name] = json!(category.is_some());
        scores[name] = field("score").unwrap_or_else(|| json!(0.0));
        types[name] = field("inputTypes").unwrap_or_else(|| json!([default_type]));
    }
    let flagged = spec.get("flagged").and_then(Value::as_bool).unwrap_or(false);
    let body = json!({"id": format!("modr-{id}"), "model": model_of(spec, req.json()), "results": [{
        "flagged": flagged, "categories": flags, "category_scores": scores, "category_applied_input_types": types}]});
    Ok(Plan::json(200, &body))
}
