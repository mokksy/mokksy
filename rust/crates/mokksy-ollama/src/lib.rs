//! Ollama wire formats (<https://github.com/ollama/ollama/blob/main/docs/api.md>): chat, generate and embed.
//!
//! Each API lives in its own module; [`register`] is the list of stub kinds they serve.
mod chat;
mod embed;
mod generate;

use mokksy_core::registry::Registry;
use mokksy_core::spec::{model_of, now, rfc3339, str_of, tokens};
use serde_json::{json, Value};

/// Adds the `ollama.*` kinds to the registry.
pub fn register(r: &mut Registry) {
    r.add_checked("ollama.chat", chat::FIELDS, chat::buffered);
    r.add_checked("ollama.chat.stream", chat::STREAM_FIELDS, chat::stream);
    r.add_checked("ollama.generate", generate::FIELDS, generate::buffered);
    r.add_checked("ollama.generate.stream", generate::STREAM_FIELDS, generate::stream);
    r.add_checked("ollama.embed", embed::FIELDS, embed::encode);
    for kind in ["ollama.chat", "ollama.chat.stream", "ollama.generate", "ollama.generate.stream"] {
        r.default_value(kind, "finishReason", json!("stop"));
    }
}

/// A stream line before the last one, with the reply in `field`.
fn line(spec: &Value, req: &Value, field: &str, content: Value) -> Value {
    json!({"model": model_of(spec, req), "created_at": rfc3339(now()), field: content, "done": false})
}

/// The last stream line, or the whole buffered answer: a [`line`] with the finish reason and statistics.
/// `reply` is the complete reply text, for the token count.
fn last_line(spec: &Value, req: &Value, field: &str, content: Value, reply: &str) -> Value {
    let mut last = line(spec, req, field, content);
    last["done"] = json!(true);
    last["done_reason"] = json!(str_of(spec, "finishReason").unwrap_or("stop"));
    last["eval_count"] = json!(tokens(reply));
    for stat in ["total_duration", "load_duration", "prompt_eval_count", "prompt_eval_duration", "eval_duration"] {
        last[stat] = json!(1);
    }
    last
}
