//! Ollama wire formats (<https://github.com/ollama/ollama/blob/main/docs/api.md>): chat, generate and embed.
//!
//! Each API lives in its own module; [`register`] is the list of stub kinds they serve.
mod chat;
mod embed;
mod generate;

use mokksy_core::registry::Registry;
use mokksy_core::spec::{model_of, now, str_of, tokens};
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

/// RFC 3339 UTC timestamp from epoch seconds (civil-from-days, no date dependency).
fn rfc3339(secs: u64) -> String {
    let (days, rem) = ((secs / 86_400) as i64, secs % 86_400);
    let z = days + 719_468;
    let era = z.div_euclid(146_097);
    let doe = z.rem_euclid(146_097);
    let yoe = (doe - doe / 1_460 + doe / 36_524 - doe / 146_096) / 365;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    let y = yoe + era * 400 + (m <= 2) as i64;
    format!("{y:04}-{m:02}-{d:02}T{:02}:{:02}:{:02}Z", rem / 3600, rem % 3600 / 60, rem % 60)
}

#[cfg(test)]
mod tests {
    #[test]
    fn rfc3339_known_dates() {
        assert_eq!(super::rfc3339(0), "1970-01-01T00:00:00Z");
        assert_eq!(super::rfc3339(1_709_210_096), "2024-02-29T12:34:56Z");
    }
}
