//! Gemini `generateContent` (JSON) and `streamGenerateContent?alt=sse` (SSE) wire format.
//! Routes embed project, location and model, so stubs carry the concrete path and need no path patterns.
use mokksy_core::plan::Plan;
use mokksy_core::registry::{Field, Registry};
use mokksy_core::spec::{chunks_of, str_of};
use serde_json::{json, Value};

fn response(spec: &Value, text: &str, finish: Option<&str>, response_id: &str) -> Value {
    let mut candidate = json!({"content": {"role": "model", "parts": [{"text": text}]}});
    if let Some(f) = finish {
        candidate["finishReason"] = json!(f);
    }
    json!({
        "candidates": [candidate],
        "promptFeedback": {},
        "usageMetadata": {"promptTokenCount": 0, "candidatesTokenCount": 0, "totalTokenCount": 0},
        "modelVersion": str_of(spec, "model").unwrap_or("gemini-pro-text-001"),
        "responseId": response_id
    })
}

const GENERATE_FIELDS: &[(&str, Field)] = &[("text", Field::Str), ("finishReason", Field::Str), ("model", Field::Str)];
const STREAM_FIELDS: &[(&str, Field)] =
    &[("chunks", Field::Array), ("finishReason", Field::Str), ("model", Field::Str)];

pub fn register(r: &mut Registry) {
    r.add_checked("gemini.generate", GENERATE_FIELDS, |spec, _, id| {
        let text = str_of(spec, "text").ok_or("gemini.generate needs `text`")?;
        let finish = str_of(spec, "finishReason").unwrap_or("STOP").to_uppercase();
        let body = response(spec, text, Some(&finish), &format!("{id:x}"));
        Ok(Plan::json(200, &body))
    });
    r.add_checked("gemini.generate.stream", STREAM_FIELDS, |spec, _, id| {
        let finish = str_of(spec, "finishReason").unwrap_or("STOP").to_uppercase();
        let rid = format!("{id:x}");
        let chunks = chunks_of(spec)?;
        // The legacy mock closes every stream with an empty-text chunk; clients rely on seeing it.
        // Only that final chunk carries the finish reason, as the real API does.
        let last = chunks.len();
        let frames = chunks
            .iter()
            .map(String::as_str)
            .chain([""])
            .enumerate()
            .map(|(i, t)| (None, response(spec, t, (i == last).then_some(finish.as_str()), &rid).to_string()));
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
