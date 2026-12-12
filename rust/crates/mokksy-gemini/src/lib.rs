//! Gemini `generateContent` (JSON) and `streamGenerateContent?alt=sse` (SSE) wire format.
//! Routes embed project, location and model, so stubs carry the concrete path and need no path patterns.
use mokksy_core::plan::Plan;
use mokksy_core::registry::{Encoder, Field, Registry};
use mokksy_core::spec::{aliased, check_keys, chunks_of, str_of, tokens, tool_calls_of};
use serde_json::{json, Value};

/// The optional `toolCalls` array `[{name, arguments?, id?}]` as `functionCall` parts; `id` is sent only if set.
/// The deprecated `functionCalls` `[{name, args?}]` is still read.
fn function_calls(spec: &Value) -> Result<Vec<Value>, String> {
    aliased(spec, "toolCalls", "functionCalls")?;
    if let Some(legacy) = spec.get("functionCalls").and_then(Value::as_array) {
        return legacy
            .iter()
            .map(|c| {
                check_keys(c, &["name", "args"], "a function call")?;
                let name = str_of(c, "name").ok_or("a function call needs a `name`")?;
                let args = c.get("args").cloned().unwrap_or_else(|| json!({}));
                if !args.is_object() {
                    return Err(format!("function call `args` must be a JSON object, got {args}"));
                }
                Ok(json!({"functionCall": {"name": name, "args": args}}))
            })
            .collect();
    }
    let given = spec.get("toolCalls").and_then(Value::as_array).into_iter().flatten();
    tool_calls_of(spec, "call", 0)?
        .into_iter()
        .zip(given)
        .map(|(c, given)| {
            let mut call = json!({"name": c.name, "args": c.arguments});
            if given.get("id").is_some() {
                call["id"] = json!(c.id);
            }
            Ok(json!({"functionCall": call}))
        })
        .collect()
}

/// Stubs may pin `messageId`; otherwise `responseId` derives from the request counter.
fn response_id(spec: &Value, id: u64) -> String {
    str_of(spec, "messageId").map_or_else(|| format!("{id:x}"), String::from)
}

/// Mock tokens in the request's `contents` text parts.
fn prompt_tokens(req: &Value) -> u64 {
    req["contents"]
        .as_array()
        .into_iter()
        .flatten()
        .flat_map(|c| c["parts"].as_array().into_iter().flatten())
        .filter_map(|p| p["text"].as_str())
        .map(tokens)
        .sum()
}

fn response(
    spec: &Value,
    prompt: u64,
    output: u64,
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
        "usageMetadata": {"promptTokenCount": prompt, "candidatesTokenCount": output, "totalTokenCount": prompt + output},
        "modelVersion": str_of(spec, "model").unwrap_or("gemini-pro-text-001"),
        "responseId": response_id
    })
}

const GENERATE_FIELDS: &[(&str, Field)] = &[
    ("text", Field::Str),
    ("toolCalls", Field::Array),
    ("functionCalls", Field::Alias("toolCalls")),
    ("finishReason", Field::Str),
    ("model", Field::Str),
    ("messageId", Field::Str),
];
const STREAM_FIELDS: &[(&str, Field)] = &[
    ("chunks", Field::Array),
    ("toolCalls", Field::Array),
    ("functionCalls", Field::Alias("toolCalls")),
    ("finishReason", Field::Str),
    ("model", Field::Str),
    ("messageId", Field::Str),
];

pub fn register(r: &mut Registry) {
    let generate: Encoder = |spec, req, id| {
        let calls = function_calls(spec)?;
        let text = str_of(spec, "text");
        if text.is_none() && calls.is_empty() {
            return Err("gemini.generate needs `text` or `toolCalls`".into());
        }
        let mut parts: Vec<Value> = text.iter().map(|t| json!({"text": t})).collect();
        parts.extend(calls);
        let finish = str_of(spec, "finishReason").unwrap_or("STOP").to_uppercase();
        let body = response(
            spec,
            prompt_tokens(&req.body),
            text.map_or(0, tokens),
            parts,
            Some(&finish),
            &response_id(spec, id),
        );
        Ok(Plan::json(200, &body))
    };
    let stream: Encoder = |spec, req, id| {
        let finish = str_of(spec, "finishReason").unwrap_or("STOP").to_uppercase();
        let rid = response_id(spec, id);
        let chunks = chunks_of(spec)?;
        let calls = function_calls(spec)?;
        // The legacy mock closes every stream with an empty-text chunk; clients rely on seeing it.
        // Only that final chunk carries the finish reason, as the real API does, and the function calls.
        let last = chunks.len();
        let prompt = prompt_tokens(&req.body);
        let (mut output, mut in_word) = (0, false);
        let frames = chunks.iter().map(String::as_str).chain([""]).enumerate().map(|(i, t)| {
            let parts = if i == last && !calls.is_empty() { calls.clone() } else { vec![json!({"text": t})] };
            // A word can span multiple chunks, including empty chunks.
            for ch in t.chars() {
                let is_word = !ch.is_whitespace();
                output += u64::from(is_word && !in_word);
                in_word = is_word;
            }
            (None, response(spec, prompt, output, parts, (i == last).then_some(finish.as_str()), &rid).to_string())
        });
        Ok(Plan::sse(frames.collect()))
    };
    r.add_checked("gemini.generate", GENERATE_FIELDS, generate)
        .add_checked("gemini.generate.stream", STREAM_FIELDS, stream)
        .add_checked("genai.generate", GENERATE_FIELDS, generate)
        .add_checked("genai.generate.stream", STREAM_FIELDS, stream);
}

#[cfg(test)]
mod tests {
    use super::*;

    // [SRV-87]
    #[test]
    fn stream_ends_with_an_empty_chunk() {
        let mut r = Registry::core();
        register(&mut r);
        let f = mokksy_core::testing::frames(
            r.get("gemini.generate.stream").unwrap()(
                &json!({"chunks": ["a", "b"]}),
                &mokksy_core::testing::request(Value::Null),
                1,
            )
            .unwrap(),
        );
        assert_eq!(f.len(), 3);
        assert_eq!(serde_json::from_str::<Value>(&f[2].1).unwrap()["candidates"][0]["content"]["parts"][0]["text"], "");
    }
}
