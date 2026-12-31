//! OpenAI wire formats: Chat Completions, Responses, Embeddings and Moderations.
//!
//! Each API lives in its own module; [`register`] is the list of stub kinds they serve.
mod chat;
mod embeddings;
mod moderation;
mod responses;

use mokksy_core::plan::Plan;
use mokksy_core::registry::Registry;
use mokksy_core::request::Request;
use mokksy_core::spec::{error_of, ERROR_FIELDS};
use serde_json::{json, Value};

/// Adds the `openai.*` kinds to the registry.
pub fn register(r: &mut Registry) {
    r.add_checked("openai.chat", chat::FIELDS, chat::completion);
    r.add_checked("openai.chat.stream", chat::STREAM_FIELDS, chat::stream);
    r.add_checked("openai.responses", responses::FIELDS, responses::buffered);
    r.add_checked("openai.responses.stream", responses::STREAM_FIELDS, responses::stream);
    r.add_checked("openai.embeddings", embeddings::FIELDS, embeddings::encode);
    r.add_checked("openai.moderation", moderation::FIELDS, moderation::encode).default_value(
        "openai.moderation",
        "flagged",
        json!(false),
    );
    r.add_checked("openai.error", ERROR_FIELDS, error);
}

fn error(spec: &Value, _: &Request, _: u64) -> Result<Plan, String> {
    let (status, message, kind) = error_of(spec, "openai.error")?;
    let kind = kind.unwrap_or(match status {
        429 => "rate_limit_error",
        503 => "service_unavailable_error",
        500.. => "server_error",
        _ => "invalid_request_error",
    });
    Ok(Plan::json(status, &json!({"error": {"message": message, "type": kind, "param": null, "code": null}})))
}
