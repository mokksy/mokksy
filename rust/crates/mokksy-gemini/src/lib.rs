//! Gemini `generateContent` (JSON), `streamGenerateContent?alt=sse` (SSE) and `embedContent` /
//! `batchEmbedContents` / `predict` embedding wire formats, shared by the Developer API and Vertex AI.
//! Routes embed project, location and model. Stubs carry the concrete path, or a regex one where a reply answers
//! several actions.
use mokksy_core::plan::Plan;
use mokksy_core::registry::{Encoder, Field, Registry};
use mokksy_core::spec::{chunks_of, str_of, tokens, tool_calls_of};
use serde_json::{json, Value};

/// The optional `toolCalls` array `[{name, arguments?, id?}]` as `functionCall` parts; `id` is sent only if set.
fn function_calls(spec: &Value) -> Result<Vec<Value>, String> {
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

/// One response; a `candidate` of `(parts, finishReason)`, or `None` when the stub's `blockReason` blocks the prompt.
fn response(
    spec: &Value,
    prompt: u64,
    output: u64,
    candidate: Option<(Vec<Value>, Option<&str>)>,
    response_id: &str,
) -> Value {
    let mut body = json!({
        "promptFeedback": {},
        "usageMetadata": usage(spec, prompt, candidate.is_some().then_some(output)),
        "modelVersion": str_of(spec, "model").unwrap_or("gemini-pro-text-001"),
        "responseId": response_id
    });
    let rated = match candidate {
        Some((parts, finish)) => {
            let mut candidate = json!({"content": {"role": "model", "parts": parts}});
            if let Some(f) = finish {
                candidate["finishReason"] = json!(f);
            }
            body["candidates"] = json!([candidate]);
            &mut body["candidates"][0]
        }
        None => {
            body["promptFeedback"]["blockReason"] = json!(str_of(spec, "blockReason").unwrap_or("").to_uppercase());
            &mut body["promptFeedback"]
        }
    };
    if let Some(ratings) = spec.get("safetyRatings").filter(|r| !r.is_null()) {
        rated["safetyRatings"] = ratings.clone();
    }
    body
}

/// Whether the stub blocks the prompt, which leaves no room for any reply content.
fn blocked(spec: &Value) -> Result<bool, String> {
    if str_of(spec, "blockReason").is_none() {
        return Ok(false);
    }
    let filled = |key: &str| spec[key].as_array().is_some_and(|a| !a.is_empty());
    if str_of(spec, "text").is_some() || ["chunks", "toolCalls", "parts"].into_iter().any(filled) {
        return Err("`blockReason` cannot be combined with `text`, `chunks`, `toolCalls` or `parts`".into());
    }
    Ok(true)
}

/// `embeddings` rows as `ContentEmbedding` objects, numbers as given.
fn embeddings(spec: &Value) -> Result<Vec<Value>, String> {
    let rows = spec.get("embeddings").and_then(Value::as_array).filter(|rows| !rows.is_empty());
    rows.ok_or("gemini.embed needs `embeddings`")?
        .iter()
        .map(|row| match row.as_array() {
            Some(values) if values.iter().all(Value::is_number) => Ok(json!({"values": values})),
            _ => Err(format!("an embedding must be an array of numbers, got {row}")),
        })
        .collect()
}

const GENERATE_FIELDS: &[(&str, Field)] = &[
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
const STREAM_FIELDS: &[(&str, Field)] = &[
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
const EMBED_FIELDS: &[(&str, Field)] = &[("embeddings", Field::Array)];

pub fn register(r: &mut Registry) {
    let generate: Encoder = |spec, req, id| {
        let (rid, prompt) = (response_id(spec, id), prompt_tokens(&req.body));
        if blocked(spec)? {
            return Ok(Plan::json(200, &response(spec, prompt, 0, None, &rid)));
        }
        let mut parts = verbatim_parts(spec)?;
        parts.extend(str_of(spec, "text").map(|t| json!({"text": t})));
        parts.extend(function_calls(spec)?);
        if parts.is_empty() {
            return Err("gemini.generate needs `text`, `toolCalls`, `parts` or `blockReason`".into());
        }
        let finish = str_of(spec, "finishReason").unwrap_or("STOP").to_uppercase();
        let output = text_tokens(&parts);
        Ok(Plan::json(200, &response(spec, prompt, output, Some((parts, Some(&finish))), &rid)))
    };
    let stream: Encoder = |spec, req, id| {
        let (rid, prompt) = (response_id(spec, id), prompt_tokens(&req.body));
        if blocked(spec)? {
            return Ok(Plan::sse(vec![(None, response(spec, prompt, 0, None, &rid).to_string())]));
        }
        let finish = str_of(spec, "finishReason").unwrap_or("STOP").to_uppercase();
        let chunks = chunks_of(spec)?;
        let mut tail = verbatim_parts(spec)?;
        let tail_tokens = text_tokens(&tail);
        tail.extend(function_calls(spec)?);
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
            let candidate = (parts, (i == last).then_some(finish.as_str()));
            (None, response(spec, prompt, total, Some(candidate), &rid).to_string())
        });
        Ok(Plan::sse(frames.collect()))
    };
    let embed: Encoder = |spec, req, _| {
        let mut rows = embeddings(spec)?;
        // the body tells the route: only `batchEmbedContents` has `requests`, only `predict` has `instances`
        let body = if req.body["requests"].is_array() {
            json!({"embeddings": rows})
        } else if req.body["instances"].is_array() {
            let predictions: Vec<Value> = rows.into_iter().map(|row| json!({"embeddings": row})).collect();
            json!({"predictions": predictions})
        } else {
            json!({"embedding": rows.swap_remove(0)})
        };
        Ok(Plan::json(200, &body))
    };
    r.add_checked("gemini.embed", EMBED_FIELDS, embed);
    r.add_checked("gemini.generate", GENERATE_FIELDS, generate).add_checked(
        "gemini.generate.stream",
        STREAM_FIELDS,
        stream,
    );
    for kind in ["gemini.generate", "gemini.generate.stream"] {
        r.default_value(kind, "finishReason", json!("STOP"));
    }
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
