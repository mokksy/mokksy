//! Gemini wire formats, shared by the Developer API and Vertex AI: `generateContent` (JSON),
//! `streamGenerateContent?alt=sse` (SSE) and the `embedContent` / `batchEmbedContents` / `predict` embeddings.
//! Routes embed project, location and model. Stubs carry the concrete path, or a regex one where a reply answers
//! several actions.
//!
//! Each API lives in its own module; [`register`] is the list of stub kinds they serve.
mod embed;
mod generate;

use mokksy_core::registry::Registry;
use serde_json::json;

/// Adds the `gemini.*` kinds to the registry.
pub fn register(r: &mut Registry) {
    r.add_checked("gemini.embed", embed::FIELDS, embed::encode);
    r.add_checked("gemini.generate", generate::FIELDS, generate::buffered);
    r.add_checked("gemini.generate.stream", generate::STREAM_FIELDS, generate::stream);
    for kind in ["gemini.generate", "gemini.generate.stream"] {
        r.default_value(kind, "finishReason", json!("STOP"));
    }
}
