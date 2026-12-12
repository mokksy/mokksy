//! Gemini `generateContent` (JSON) and `streamGenerateContent?alt=sse` (SSE) wire format.
//! Routes embed project, location and model, so stubs carry the concrete path and need no path patterns.
use mokksy_core::plan::Plan;
use mokksy_core::registry::{Field, Registry};
use mokksy_core::spec::{check_keys, chunks_of, str_of, tokens};
use serde_json::{json, Value};

/// The optional `functionCalls` array `[{name, args?}]` as `functionCall` parts.
fn function_calls(spec: &Value) -> Result<Vec<Value>, String> {
    let calls = spec.get("functionCalls").and_then(Value::as_array);
    calls
        .into_iter()
        .flatten()
        .map(|c| {
            check_keys(c, &["name", "args"], "a function call")?;
            let name = str_of(c, "name").ok_or("a function call needs a `name`")?;
            let args = c.get("args").cloned().unwrap_or_else(|| json!({}));
            if !args.is_object() {
                return Err(format!("function call `args` must be a JSON object, got {args}"));
            }
            Ok(json!({"functionCall": {"name": name, "args": args}}))
        })
        .collect()
}

/// Usage in mock tokens: words of the request `contents` text parts, and of the reply text so far.
fn usage(req: &Value, reply: &str) -> Value {
    let (prompt, out) = (
        req["contents"]
            .as_array()
            .into_iter()
            .flatten()
            .flat_map(|c| c["parts"].as_array().into_iter().flatten())
            .filter_map(|p| p["text"].as_str())
            .map(tokens)
            .sum::<u64>(),
        tokens(reply),
    );
    json!({"promptTokenCount": prompt, "candidatesTokenCount": out, "totalTokenCount": prompt + out})
}

fn response(
    spec: &Value,
    req: &Value,
    reply: &str,
    parts: Vec<Value>,
    finish: Option<&str>,
    response_id: &str,
) -> Value {
    let mut candidate = json!({"content": {"role": "model", "parts": parts}});
    if let Some(f) = finish {
        candidate["finishReason"] = json!(f);
    }
    json!({
        "candidates": [candidate],
        "promptFeedback": {},
        "usageMetadata": usage(req, reply),
        "modelVersion": str_of(spec, "model").unwrap_or("gemini-pro-text-001"),
        "responseId": response_id
    })
}

const GENERATE_FIELDS: &[(&str, Field)] =
    &[("text", Field::Str), ("functionCalls", Field::Array), ("finishReason", Field::Str), ("model", Field::Str)];
const STREAM_FIELDS: &[(&str, Field)] =
    &[("chunks", Field::Array), ("functionCalls", Field::Array), ("finishReason", Field::Str), ("model", Field::Str)];

pub fn register(r: &mut Registry) {
    r.add_checked("gemini.generate", GENERATE_FIELDS, |spec, req, id| {
        let calls = function_calls(spec)?;
        let text = str_of(spec, "text");
        if text.is_none() && calls.is_empty() {
            return Err("gemini.generate needs `text` or `functionCalls`".into());
        }
        let mut parts: Vec<Value> = text.iter().map(|t| json!({"text": t})).collect();
        parts.extend(calls);
        let finish = str_of(spec, "finishReason").unwrap_or("STOP").to_uppercase();
        let body = response(spec, req, text.unwrap_or(""), parts, Some(&finish), &format!("{id:x}"));
        Ok(Plan::json(200, &body))
    });
    r.add_checked("gemini.generate.stream", STREAM_FIELDS, |spec, req, id| {
        let finish = str_of(spec, "finishReason").unwrap_or("STOP").to_uppercase();
        let rid = format!("{id:x}");
        let chunks = chunks_of(spec)?;
        let calls = function_calls(spec)?;
        // The legacy mock closes every stream with an empty-text chunk; clients rely on seeing it.
        // Only that final chunk carries the finish reason, as the real API does, and the function calls.
        let last = chunks.len();
        let frames = chunks.iter().map(String::as_str).chain([""]).enumerate().map(|(i, t)| {
            let parts = if i == last && !calls.is_empty() { calls.clone() } else { vec![json!({"text": t})] };
            // usage is cumulative: each frame counts the text streamed up to and including it
            let sofar = chunks.iter().take(i + 1).map(String::as_str).collect::<String>();
            (None, response(spec, req, &sofar, parts, (i == last).then_some(finish.as_str()), &rid).to_string())
        });
        Ok(Plan::Sse(frames.collect()))
    });
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn stream_ends_with_an_empty_chunk() {
        let mut r = Registry::core();
        register(&mut r);
        let Plan::Sse(f) =
            r.get("gemini.generate.stream").unwrap()(&json!({"chunks": ["a", "b"]}), &Value::Null, 1).unwrap()
        else {
            panic!("expected sse")
        };
        assert_eq!(f.len(), 3);
        assert_eq!(serde_json::from_str::<Value>(&f[2].1).unwrap()["candidates"][0]["content"]["parts"][0]["text"], "");
    }
}
