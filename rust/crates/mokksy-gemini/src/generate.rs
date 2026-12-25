//! `generateContent` and `streamGenerateContent`.
use mokksy_core::plan::Plan;
use mokksy_core::registry::{Field, Fields};
use mokksy_core::request::Request;
use mokksy_core::spec::{given_tool_calls, optional_chunks, str_of, tokens, ToolCall};
use serde_json::{json, Value};

pub const FIELDS: Fields = &[
    ("text", Field::Str),
    ("parts", Field::Array),
    ("toolCalls", Field::Array),
    ("finishReason", Field::Str),
    ("blockReason", Field::Str),
    ("safetyRatings", Field::Array),
    ("usage", Field::Object),
    ("model", Field::Str),
    ("messageId", Field::Str),
];
pub const STREAM_FIELDS: Fields = &[
    ("chunks", Field::Array),
    ("parts", Field::Array),
    ("toolCalls", Field::Array),
    ("finishReason", Field::Str),
    ("blockReason", Field::Str),
    ("safetyRatings", Field::Array),
    ("usage", Field::Object),
    ("model", Field::Str),
    ("messageId", Field::Str),
];

pub fn buffered(spec: &Value, req: &Request, id: u64) -> Result<Plan, String> {
    let prompt = prompt_tokens(req.json());
    if is_blocked(spec)? {
        return Ok(Plan::json(200, &blocked(spec, id, prompt)));
    }
    let mut parts = verbatim_parts(spec)?;
    parts.extend(str_of(spec, "text").map(|t| json!({"text": t})));
    parts.extend(given_tool_calls(spec)?.iter().map(function_call));
    if parts.is_empty() {
        return Err("gemini.generate needs `text`, `toolCalls`, `parts` or `blockReason`".into());
    }
    let usage = usage(spec, prompt, Some(text_tokens(&parts)));
    Ok(Plan::json(200, &reply(spec, id, usage, parts, Some(&finish_reason(spec)))))
}

pub fn stream(spec: &Value, req: &Request, id: u64) -> Result<Plan, String> {
    let prompt = prompt_tokens(req.json());
    if is_blocked(spec)? {
        return Ok(Plan::sse(vec![(None, blocked(spec, id, prompt).to_string())]));
    }
    let finish = finish_reason(spec);
    let calls = given_tool_calls(spec)?;
    let chunks = optional_chunks(spec, &calls)?;
    let mut tail = verbatim_parts(spec)?;
    let tail_tokens = text_tokens(&tail);
    tail.extend(calls.iter().map(function_call));
    // The legacy mock closes every stream with an empty-text chunk; clients rely on seeing it.
    // Only that final chunk carries the finish reason, as the real API does, and any non-text parts.
    let last = chunks.len();
    let (mut output, mut in_word) = (0, false);
    let frames = chunks.iter().map(String::as_str).chain([""]).enumerate().map(|(i, t)| {
        let parts = if i == last && !tail.is_empty() { tail.clone() } else { vec![json!({"text": t})] };
        // A word can span multiple chunks, including empty chunks.
        for ch in t.chars() {
            let is_word = !ch.is_whitespace();
            output += u64::from(is_word && !in_word);
            in_word = is_word;
        }
        let total = if i == last { output + tail_tokens } else { output };
        let finish = (i == last).then_some(finish.as_str());
        (None, reply(spec, id, usage(spec, prompt, Some(total)), parts, finish).to_string())
    });
    Ok(Plan::sse(frames.collect()))
}

/// A response with one candidate; only the last one of a stream has a finish reason.
fn reply(spec: &Value, id: u64, usage: Value, parts: Vec<Value>, finish: Option<&str>) -> Value {
    let mut candidate = json!({"content": {"role": "model", "parts": parts}});
    if let Some(finish) = finish {
        candidate["finishReason"] = json!(finish);
    }
    add_safety_ratings(spec, &mut candidate);
    let mut body = envelope(spec, id, usage);
    body["candidates"] = json!([candidate]);
    body
}

/// The response to a prompt the stub's `blockReason` blocks: no candidates.
fn blocked(spec: &Value, id: u64, prompt: u64) -> Value {
    let mut body = envelope(spec, id, usage(spec, prompt, None));
    let feedback = &mut body["promptFeedback"];
    feedback["blockReason"] = json!(str_of(spec, "blockReason").unwrap_or("").to_uppercase());
    add_safety_ratings(spec, feedback);
    body
}

/// The fields every response has. Stubs may pin `messageId`; otherwise `responseId` derives from the request counter.
fn envelope(spec: &Value, id: u64, usage: Value) -> Value {
    json!({
        "promptFeedback": {},
        "usageMetadata": usage,
        "modelVersion": str_of(spec, "model").unwrap_or("gemini-pro-text-001"),
        "responseId": str_of(spec, "messageId").map_or_else(|| format!("{id:x}"), String::from)
    })
}

fn add_safety_ratings(spec: &Value, rated: &mut Value) {
    if let Some(ratings) = spec.get("safetyRatings").filter(|r| !r.is_null()) {
        rated["safetyRatings"] = ratings.clone();
    }
}

fn finish_reason(spec: &Value) -> String {
    str_of(spec, "finishReason").unwrap_or("STOP").to_uppercase()
}

/// A `functionCall` part; its `id` is sent only if the stub sets it.
fn function_call(call: &ToolCall) -> Value {
    let mut out = json!({"name": call.name, "args": call.arguments});
    if let Some(id) = &call.id {
        out["id"] = json!(id);
    }
    json!({"functionCall": out})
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

/// The optional `parts` array of Gemini `Part` objects, sent as given.
fn verbatim_parts(spec: &Value) -> Result<Vec<Value>, String> {
    let parts = spec.get("parts").and_then(Value::as_array).cloned().unwrap_or_default();
    match parts.iter().all(Value::is_object) {
        true => Ok(parts),
        false => Err("`parts` must be objects".into()),
    }
}

/// Mock tokens in the text parts a model answers with; thoughts are reported as `thoughtsTokenCount` instead.
fn text_tokens(parts: &[Value]) -> u64 {
    parts.iter().filter(|p| p["thought"] != true).filter_map(|p| p["text"].as_str()).map(tokens).sum()
}

/// Computed counts with the stub's `usage` fields on top; `output` is `None` for a blocked prompt.
fn usage(spec: &Value, prompt: u64, output: Option<u64>) -> Value {
    let mut usage = json!({"promptTokenCount": prompt});
    if let Some(output) = output {
        usage["candidatesTokenCount"] = json!(output);
    }
    let given = spec.get("usage").and_then(Value::as_object);
    for (key, value) in given.into_iter().flatten() {
        usage[key] = value.clone();
    }
    if given.is_none_or(|u| !u.contains_key("totalTokenCount")) {
        // cached tokens are part of the prompt, so they are not added
        let counted = ["promptTokenCount", "candidatesTokenCount", "thoughtsTokenCount", "toolUsePromptTokenCount"];
        let total = counted.iter().filter_map(|k| usage[*k].as_u64()).fold(0, u64::saturating_add);
        usage["totalTokenCount"] = json!(total);
    }
    usage
}

/// Whether the stub blocks the prompt, which leaves no room for any reply content.
fn is_blocked(spec: &Value) -> Result<bool, String> {
    if str_of(spec, "blockReason").is_none() {
        return Ok(false);
    }
    let filled = |key: &str| spec[key].as_array().is_some_and(|a| !a.is_empty());
    if str_of(spec, "text").is_some() || ["chunks", "toolCalls", "parts"].into_iter().any(filled) {
        return Err("`blockReason` cannot be combined with `text`, `chunks`, `toolCalls` or `parts`".into());
    }
    Ok(true)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_huge_usage_total_saturates() {
        // [GEMINI-6]
        let spec = json!({"usage": {"promptTokenCount": u64::MAX, "candidatesTokenCount": 1}});
        assert_eq!(usage(&spec, 0, Some(0))["totalTokenCount"], json!(u64::MAX));
    }

    #[test]
    fn stream_ends_with_an_empty_chunk() {
        // [GEMINI-3]
        let mut r = mokksy_core::registry::Registry::core();
        crate::register(&mut r);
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
