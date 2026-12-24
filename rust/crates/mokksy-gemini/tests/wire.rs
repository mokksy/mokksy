//! The exact output of the Gemini response kinds.
use mokksy_core::registry::Registry;
use mokksy_core::testing;
use serde_json::{json, Value};

fn registry() -> Registry {
    let mut r = Registry::core();
    mokksy_gemini::register(&mut r);
    r
}

fn weather() -> Value {
    json!([{"name": "get_weather", "arguments": {"city": "Tallinn"}}])
}

fn call_part() -> Value {
    json!({"functionCall": {"name": "get_weather", "args": {"city": "Tallinn"}}})
}

#[test]
fn gemini_generate_with_a_function_call() {
    // [GEMINI-4]
    let body =
        testing::body(&registry(), json!({"kind": "gemini.generate", "text": "Checking", "toolCalls": weather()}));
    assert_eq!(body["candidates"][0]["content"]["parts"], json!([{"text": "Checking"}, call_part()]));
    assert_eq!(body["candidates"][0]["finishReason"], "STOP");
}

#[test]
fn gemini_stream_sends_function_calls_in_the_final_frame() {
    // [GEMINI-4]
    let events = testing::events(
        &registry(),
        json!({"kind": "gemini.generate.stream", "chunks": ["a"], "toolCalls": weather()}),
        json!({}),
    );
    let parts: Vec<&Value> = events.iter().map(|(_, d)| &d["candidates"][0]["content"]["parts"]).collect();
    assert_eq!(parts, [&json!([{"text": "a"}]), &json!([call_part()])]);
    assert_eq!(events[1].1["candidates"][0]["finishReason"], "STOP");
}

#[test]
fn gemini_usage_counts_words_buffered_and_streamed() {
    // [SRV-130]
    let request = json!({"contents": [{"role": "user", "parts": [{"text": "say hello now"}]}]});
    let usage =
        |p: u64, c: u64, t: u64| json!({"promptTokenCount": p, "candidatesTokenCount": c, "totalTokenCount": t});
    let spec = json!({"kind": "gemini.generate", "text": "Hello there world"});
    let mokksy_core::plan::Plan::Body { body, .. } = testing::plan(&registry(), spec, request.clone()) else {
        panic!("expected a body")
    };
    assert_eq!(testing::parse(&body)["usageMetadata"], usage(3, 3, 6));
    let spec = json!({"kind": "gemini.generate.stream", "chunks": ["Hel", "", "lo\u{2003}", "there world"]});
    let usages: Vec<Value> =
        testing::events(&registry(), spec, request.clone()).iter().map(|(_, d)| d["usageMetadata"].clone()).collect();
    assert_eq!(usages, [usage(3, 1, 4), usage(3, 1, 4), usage(3, 1, 4), usage(3, 3, 6), usage(3, 3, 6)]);
    let spec = json!({"kind": "gemini.generate", "toolCalls": weather()});
    let mokksy_core::plan::Plan::Body { body, .. } = testing::plan(&registry(), spec, request) else {
        panic!("expected a body")
    };
    assert_eq!(testing::parse(&body)["usageMetadata"]["candidatesTokenCount"], 0);
}

#[test]
fn message_id_becomes_the_response_id() {
    // [GEMINI-3, SRV-85]
    let body = testing::body(&registry(), json!({"kind": "gemini.generate", "text": "Hi", "messageId": "resp-1"}));
    assert_eq!(body["responseId"], "resp-1");
    let events = testing::events(
        &registry(),
        json!({"kind": "gemini.generate.stream", "chunks": ["a"], "messageId": "r"}),
        json!({}),
    );
    assert!(events.iter().all(|(_, d)| d["responseId"] == "r"));
    assert_eq!(testing::body(&registry(), json!({"kind": "gemini.generate", "text": "Hi"}))["responseId"], "7");
}

#[test]
fn tool_call_id_is_sent_only_when_set() {
    // [GEMINI-4, SRV-85]
    let calls = json!([{"name": "a", "id": "call-1"}, {"name": "b"}]);
    let body = testing::body(&registry(), json!({"kind": "gemini.generate", "toolCalls": calls}));
    let parts = &body["candidates"][0]["content"]["parts"];
    assert_eq!(parts[0]["functionCall"], json!({"name": "a", "args": {}, "id": "call-1"}));
    assert_eq!(parts[1]["functionCall"], json!({"name": "b", "args": {}}));
}

fn buffered(spec: Value, request: Value) -> Value {
    let mokksy_core::plan::Plan::Body { body, .. } = testing::plan(&registry(), spec, request) else {
        panic!("expected a body")
    };
    testing::parse(&body)
}

fn encode(spec: Value) -> Result<mokksy_core::plan::Plan, String> {
    let kind = spec["kind"].as_str().unwrap().to_string();
    registry().check_fields(&kind, &spec)?;
    registry().get(&kind).unwrap()(&spec, &testing::request(Value::Null), 0)
}

fn hello() -> Value {
    json!({"contents": [{"role": "user", "parts": [{"text": "say hello now"}]}]})
}

fn rating() -> Value {
    json!([{"category": "HARM_CATEGORY_HARASSMENT", "probability": "HIGH"}])
}

#[test]
fn usage_overrides_counts_and_recomputes_the_total() {
    // [GEMINI-6]
    let usage = json!({"cachedContentTokenCount": 2, "thoughtsTokenCount": 12, "toolUsePromptTokenCount": 1});
    let expected = json!({"promptTokenCount": 3, "candidatesTokenCount": 1, "cachedContentTokenCount": 2,
        "thoughtsTokenCount": 12, "toolUsePromptTokenCount": 1, "totalTokenCount": 17});
    let body = buffered(json!({"kind": "gemini.generate", "text": "Hi", "usage": usage}), hello());
    assert_eq!(body["usageMetadata"], expected);
    let spec = json!({"kind": "gemini.generate.stream", "chunks": ["Hi"], "usage": usage});
    let events = testing::events(&registry(), spec, hello());
    assert!(events.iter().all(|(_, d)| d["usageMetadata"] == expected), "{events:?}");
    let spec =
        json!({"kind": "gemini.generate", "text": "Hi", "usage": {"promptTokenCount": 10, "totalTokenCount": 99}});
    assert_eq!(
        buffered(spec, hello())["usageMetadata"],
        json!({"promptTokenCount": 10, "candidatesTokenCount": 1, "totalTokenCount": 99})
    );
}

#[test]
fn blocked_prompt_has_no_candidates() {
    // [GEMINI-7, GEMINI-8]
    let spec = json!({"kind": "gemini.generate", "blockReason": "safety", "safetyRatings": rating()});
    let body = buffered(spec, hello());
    assert_eq!(body.get("candidates"), None);
    assert_eq!(body["promptFeedback"], json!({"blockReason": "SAFETY", "safetyRatings": rating()}));
    assert_eq!(body["usageMetadata"], json!({"promptTokenCount": 3, "totalTokenCount": 3}));
    let spec = json!({"kind": "gemini.generate.stream", "blockReason": "OTHER"});
    let events = testing::events(&registry(), spec, hello());
    assert_eq!(events.len(), 1);
    assert_eq!(events[0].1.get("candidates"), None);
    assert_eq!(events[0].1["promptFeedback"], json!({"blockReason": "OTHER"}));
}

#[test]
fn block_reason_excludes_reply_content() {
    // [GEMINI-7]
    for (kind, field, value) in [
        ("gemini.generate", "text", json!("Hi")),
        ("gemini.generate", "toolCalls", weather()),
        ("gemini.generate", "parts", json!([{"text": "Hi"}])),
        ("gemini.generate.stream", "chunks", json!(["a"])),
        ("gemini.generate.stream", "toolCalls", weather()),
    ] {
        let mut spec = json!({"kind": kind, "blockReason": "SAFETY"});
        spec[field] = value;
        assert!(encode(spec).is_err(), "{kind} with {field}");
    }
}

#[test]
fn parts_are_sent_verbatim_before_text_and_calls() {
    // [GEMINI-8]
    let parts = json!([
        {"text": "let me think", "thought": true},
        {"inlineData": {"mimeType": "image/png", "data": "AA=="}},
        {"functionCall": {"name": "a", "args": {}}, "thoughtSignature": "c2ln"},
        {"text": "two words"}
    ]);
    let spec = json!({"kind": "gemini.generate", "parts": parts, "text": "Hi", "toolCalls": weather(),
        "finishReason": "SAFETY", "safetyRatings": rating()});
    let body = buffered(spec, hello());
    let mut expected = parts.as_array().unwrap().clone();
    expected.extend([json!({"text": "Hi"}), call_part()]);
    assert_eq!(body["candidates"][0]["content"]["parts"], Value::Array(expected));
    assert_eq!(body["candidates"][0]["finishReason"], "SAFETY");
    assert_eq!(body["candidates"][0]["safetyRatings"], rating());
    assert_eq!(body["promptFeedback"], json!({}));
    assert_eq!(body["usageMetadata"]["candidatesTokenCount"], 3, "thought words are not candidate tokens");
    assert!(encode(json!({"kind": "gemini.generate", "parts": ["text"]})).is_err());
    assert!(encode(json!({"kind": "gemini.generate", "parts": []})).is_err());
}

#[test]
fn stream_sends_parts_in_the_final_frame() {
    // [GEMINI-8]
    let part = json!({"inlineData": {"mimeType": "image/png", "data": "AA=="}});
    let spec = json!({"kind": "gemini.generate.stream", "chunks": ["a"], "parts": [part, {"text": "b c"}],
        "safetyRatings": rating()});
    let events = testing::events(&registry(), spec, hello());
    assert_eq!(events.len(), 2);
    assert_eq!(events[1].1["candidates"][0]["content"]["parts"], json!([part, {"text": "b c"}]));
    assert_eq!(events[0].1["usageMetadata"]["candidatesTokenCount"], 1);
    assert_eq!(events[1].1["usageMetadata"]["candidatesTokenCount"], 3);
}

#[test]
fn embed_answers_batch_and_single_requests() {
    // [GEMINI-9]
    let spec = json!({"kind": "gemini.embed", "embeddings": [[0.1, 2], [3]]});
    let batch = buffered(spec.clone(), json!({"requests": [{}, {}]}));
    assert_eq!(batch, json!({"embeddings": [{"values": [0.1, 2]}, {"values": [3]}]}));
    let predicted = buffered(spec.clone(), json!({"instances": [{}, {}]}));
    assert_eq!(
        predicted,
        json!({"predictions": [{"embeddings": {"values": [0.1, 2]}}, {"embeddings": {"values": [3]}}]})
    );
    let single = json!({"embedding": {"values": [0.1, 2]}});
    assert_eq!(buffered(spec.clone(), json!({"content": {}})), single);
    assert_eq!(buffered(spec, Value::Null), single);
}

#[test]
fn embed_rejects_missing_or_non_numeric_vectors() {
    // [GEMINI-9]
    for spec in [
        json!({"kind": "gemini.embed"}),
        json!({"kind": "gemini.embed", "embeddings": []}),
        json!({"kind": "gemini.embed", "embeddings": [1]}),
        json!({"kind": "gemini.embed", "embeddings": [["a"]]}),
    ] {
        assert!(encode(spec.clone()).is_err(), "{spec}");
    }
}

#[test]
fn stream_with_only_a_function_call_needs_no_chunks() {
    // [GEMINI-4, SRV-85]
    let spec = json!({"kind": "gemini.generate.stream", "toolCalls": weather()});
    let events = testing::events(&registry(), spec, hello());
    assert_eq!(events.len(), 1);
    assert_eq!(events[0].1["candidates"][0]["content"]["parts"], json!([call_part()]));
    assert!(encode(json!({"kind": "gemini.generate.stream"})).is_err());
}
