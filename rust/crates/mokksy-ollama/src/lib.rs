//! Ollama wire format: `/api/chat`, `/api/generate` (NDJSON streaming) and `/api/embed`.
use mokksy_core::plan::Plan;
use mokksy_core::registry::{Field, Registry};
use mokksy_core::spec::{chunks_of, model_of, now, str_of, tool_calls_of};
use serde_json::{json, Value};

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

fn stats(spec: &Value, done: bool) -> Value {
    if done {
        json!({"done": true, "done_reason": str_of(spec, "finishReason").unwrap_or("stop"), "total_duration": 1, "load_duration": 1,
               "prompt_eval_count": 1, "prompt_eval_duration": 1, "eval_count": 1, "eval_duration": 1})
    } else {
        json!({"done": false})
    }
}

fn line(spec: &Value, req: &Value, field: (&str, Value), done: bool) -> String {
    let mut v = json!({"model": model_of(spec, req), "created_at": rfc3339(now())});
    let (k, content) = field;
    v[k] = content;
    v.as_object_mut().unwrap().extend(stats(spec, done).as_object().unwrap().clone());
    v.to_string()
}

/// `toolCalls` as Ollama `tool_calls`: `[{name, arguments?}]` is rendered; the legacy raw
/// `[{function: {name, arguments}}]` passes through unchanged. Ollama has no tool call `id`.
fn tool_calls(spec: &Value) -> Result<Vec<Value>, String> {
    let given = spec.get("toolCalls").and_then(Value::as_array).map_or(&[][..], Vec::as_slice);
    if given.iter().any(|c| c.get("id").is_some()) {
        return Err("Ollama tool calls have no `id`".into());
    }
    let raw = given.iter().filter(|c| c.get("function").is_some()).count();
    if raw == given.len() {
        if raw > 0 {
            return Ok(given.to_vec());
        }
    } else if raw > 0 {
        return Err("`toolCalls` mixes `{name, arguments}` and raw `{function}` elements".into());
    }
    Ok(tool_calls_of(spec, "", 0)?
        .into_iter()
        .map(|c| json!({"function": {"name": c.name, "arguments": c.arguments}}))
        .collect())
}

fn chat_message(text: &str, calls: &[Value]) -> Value {
    let mut m = json!({"role": "assistant", "content": text});
    if !calls.is_empty() {
        m["tool_calls"] = json!(calls);
    }
    m
}

const CHAT_FIELDS: &[(&str, Field)] =
    &[("text", Field::Str), ("toolCalls", Field::Array), ("finishReason", Field::Str), ("model", Field::Str)];
const CHAT_STREAM_FIELDS: &[(&str, Field)] =
    &[("chunks", Field::Array), ("toolCalls", Field::Array), ("finishReason", Field::Str), ("model", Field::Str)];
const GENERATE_FIELDS: &[(&str, Field)] = &[("text", Field::Str), ("finishReason", Field::Str), ("model", Field::Str)];
const STREAM_FIELDS: &[(&str, Field)] =
    &[("chunks", Field::Array), ("finishReason", Field::Str), ("model", Field::Str)];
const EMBED_FIELDS: &[(&str, Field)] = &[("embeddings", Field::Array), ("model", Field::Str)];

pub fn register(r: &mut Registry) {
    r.add_checked("ollama.chat", CHAT_FIELDS, |spec, req, _| {
        let calls = tool_calls(spec)?;
        let text = str_of(spec, "text");
        if text.is_none() && calls.is_empty() {
            return Err("ollama.chat needs `text` or `toolCalls`".into());
        }
        Ok(Plan::Body {
            status: 200,
            content_type: "application/json".into(),
            body: line(spec, &req.body, ("message", chat_message(text.unwrap_or(""), &calls)), true),
        })
    });
    r.add_checked("ollama.chat.stream", CHAT_STREAM_FIELDS, |spec, req, _| {
        let calls = tool_calls(spec)?;
        let msg = |t: &str| json!({"role": "assistant", "content": t});
        let mut lines = vec![line(spec, &req.body, ("message", msg("")), false)];
        lines.extend(chunks_of(spec)?.iter().map(|c| line(spec, &req.body, ("message", msg(c)), false)));
        if !calls.is_empty() {
            lines.push(line(spec, &req.body, ("message", chat_message("", &calls)), false));
        }
        lines.push(line(spec, &req.body, ("message", msg("")), true));
        Ok(Plan::lines(lines))
    });
    r.add_checked("ollama.generate", GENERATE_FIELDS, |spec, req, _| {
        let text = str_of(spec, "text").ok_or("ollama.generate needs `text`")?;
        Ok(Plan::Body {
            status: 200,
            content_type: "application/json".into(),
            body: line(spec, &req.body, ("response", json!(text)), true),
        })
    });
    r.add_checked("ollama.generate.stream", STREAM_FIELDS, |spec, req, _| {
        let mut lines = vec![line(spec, &req.body, ("response", json!("")), false)];
        lines.extend(chunks_of(spec)?.iter().map(|c| line(spec, &req.body, ("response", json!(c)), false)));
        let mut last: Value = serde_json::from_str(&line(spec, &req.body, ("response", json!("")), true)).unwrap();
        last["context"] = json!([1, 2, 3]);
        lines.push(last.to_string());
        Ok(Plan::lines(lines))
    });
    r.add_checked("ollama.embed", EMBED_FIELDS, |spec, req, _| {
        let rows = spec.get("embeddings").ok_or("ollama.embed needs `embeddings`")?;
        let body = json!({"model": model_of(spec, &req.body), "created_at": rfc3339(now()), "embeddings": rows, "total_duration": 1, "load_duration": 1, "prompt_eval_count": 1});
        Ok(Plan::json(200, &body))
    });
}

#[cfg(test)]
mod tests {
    #[test]
    fn rfc3339_known_dates() {
        assert_eq!(super::rfc3339(0), "1970-01-01T00:00:00Z");
        assert_eq!(super::rfc3339(1_709_210_096), "2024-02-29T12:34:56Z");
    }
}
