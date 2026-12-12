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
    json!([{"name": "get_weather", "args": {"city": "Tallinn"}}])
}

fn call_part() -> Value {
    json!({"functionCall": {"name": "get_weather", "args": {"city": "Tallinn"}}})
}

#[test]
fn legacy_response_kinds_use_the_same_encoders() {
    let registry = registry();
    let body = |kind| testing::body(&registry, json!({"kind": kind, "text": "hello"}));
    assert_eq!(body("genai.generate"), body("gemini.generate"));
    let events = |kind| testing::events(&registry, json!({"kind": kind, "chunks": ["hello"]}), json!({}));
    assert_eq!(events("genai.generate.stream"), events("gemini.generate.stream"));
}

#[test]
fn gemini_generate_with_a_function_call() {
    // [SRV-78]
    let body =
        testing::body(&registry(), json!({"kind": "gemini.generate", "text": "Checking", "functionCalls": weather()}));
    assert_eq!(body["candidates"][0]["content"]["parts"], json!([{"text": "Checking"}, call_part()]));
    assert_eq!(body["candidates"][0]["finishReason"], "STOP");
}

#[test]
fn gemini_stream_sends_function_calls_in_the_final_frame() {
    // [SRV-78]
    let events = testing::events(
        &registry(),
        json!({"kind": "gemini.generate.stream", "chunks": ["a"], "functionCalls": weather()}),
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
    let spec = json!({"kind": "gemini.generate", "functionCalls": weather()});
    let mokksy_core::plan::Plan::Body { body, .. } = testing::plan(&registry(), spec, request) else {
        panic!("expected a body")
    };
    assert_eq!(testing::parse(&body)["usageMetadata"]["candidatesTokenCount"], 0);
}
