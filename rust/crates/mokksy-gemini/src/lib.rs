//! Gemini wire formats, shared by the Developer API and Vertex AI: `generateContent` (JSON),
//! `streamGenerateContent?alt=sse` (SSE) and the `embedContent` / `batchEmbedContents` / `predict` embeddings.
//! Routes embed project, location and model. Stubs carry the concrete path, or a regex one where a reply answers
//! several actions.
//!
//! Each API lives in its own module; [`register`] is the list of stub kinds they serve.
mod embed;
mod generate;

use mokksy_core::plan::Plan;
use mokksy_core::registry::Registry;
use mokksy_core::request::Request;
use mokksy_core::spec::{error_of, ERROR_FIELDS};
use serde_json::{json, Value};

/// Adds the `gemini.*` kinds to the registry.
pub fn register(r: &mut Registry) {
    r.add_checked("gemini.embed", embed::FIELDS, embed::encode);
    r.add_checked("gemini.generate", generate::FIELDS, generate::buffered);
    r.add_checked("gemini.generate.stream", generate::STREAM_FIELDS, generate::stream);
    for kind in ["gemini.generate", "gemini.generate.stream"] {
        r.default_value(kind, "finishReason", json!("STOP"));
    }
    r.add_checked("gemini.error", ERROR_FIELDS, error);
}

/// `type` is the error's `status`, a canonical code name
/// (<https://github.com/googleapis/googleapis/blob/master/google/rpc/code.proto>).
fn error(spec: &Value, _: &Request, _: u64) -> Result<Plan, String> {
    let (status, message, kind) = error_of(spec, "gemini.error")?;
    let kind = kind.unwrap_or(match status {
        401 => "UNAUTHENTICATED",
        403 => "PERMISSION_DENIED",
        404 => "NOT_FOUND",
        409 => "ABORTED",
        429 => "RESOURCE_EXHAUSTED",
        499 => "CANCELLED",
        501 => "UNIMPLEMENTED",
        503 => "UNAVAILABLE",
        504 => "DEADLINE_EXCEEDED",
        500.. => "INTERNAL",
        _ => "INVALID_ARGUMENT",
    });
    Ok(Plan::json(status, &json!({"error": {"code": status, "message": message, "status": kind}})))
}
