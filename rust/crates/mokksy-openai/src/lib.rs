//! OpenAI wire formats: Chat Completions, Responses, Embeddings and Moderations.
//!
//! Each API lives in its own module; [`register`] is the list of stub kinds they serve.
mod chat;
mod embeddings;
mod moderation;
mod responses;

use mokksy_core::registry::Registry;
use serde_json::json;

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
}
