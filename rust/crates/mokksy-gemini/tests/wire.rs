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
