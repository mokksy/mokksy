//! The exact output of every Anthropic response kind.
use mokksy_core::registry::Registry;
use mokksy_core::testing;
use serde_json::{json, Value};

fn registry() -> Registry {
    let mut r = Registry::core();
    mokksy_anthropic::register(&mut r);
    r
}

fn body(spec: Value) -> Value {
    testing::body(&registry(), spec)
}

fn events(spec: Value, request: Value) -> Vec<(Option<String>, Value)> {
    testing::events(&registry(), spec, request)
}

fn weather() -> Value {
    json!([{"name": "get_weather", "arguments": {"city": "Tallinn"}}])
}

fn message(content: Value, stop: Value, tokens: u64) -> Value {
    json!({"id": "msg_7", "type": "message", "role": "assistant", "model": "m", "content": content,
        "container": null, "diagnostics": null, "stop_details": null, "stop_reason": stop, "stop_sequence": null,
        "usage": {"input_tokens": 1, "output_tokens": tokens, "cache_creation_input_tokens": 0,
            "cache_read_input_tokens": 0, "cache_creation": null, "inference_geo": null,
            "output_tokens_details": null, "server_tool_use": null, "service_tier": null, "speed": null}})
}

fn tool_use(input: Value) -> Value {
    json!({"type": "tool_use", "id": "toolu_7_0", "name": "get_weather", "input": input, "caller": {"type": "direct"}})
}

#[test]
fn anthropic_message() {
    // [SRV-84]
    assert_eq!(
        body(json!({"kind": "anthropic.messages", "text": "Hello there"})),
        message(json!([{"type": "text", "text": "Hello there", "citations": null}]), json!("end_turn"), 2)
    );
}

#[test]
fn anthropic_message_with_a_tool_call() {
    // [SRV-84, SRV-85]
    assert_eq!(
        body(json!({"kind": "anthropic.messages", "text": "Checking", "toolCalls": weather()})),
        message(
            json!([{"type": "text", "text": "Checking", "citations": null}, tool_use(json!({"city": "Tallinn"}))]),
            json!("tool_use"),
            1
        )
    );
}

fn event(data: Value) -> (Option<String>, Value) {
    (data["type"].as_str().map(String::from), data)
}

fn message_start() -> (Option<String>, Value) {
    event(json!({"type": "message_start", "message": message(json!([]), Value::Null, 1)}))
}

fn message_end(stop: &str, tokens: u64) -> [(Option<String>, Value); 2] {
    [
        event(json!({"type": "message_delta", "delta": {"container": null, "stop_details": null,
            "stop_reason": stop, "stop_sequence": null}, "usage": {"input_tokens": 1, "output_tokens": tokens,
            "cache_creation_input_tokens": 0, "cache_read_input_tokens": 0, "output_tokens_details": null,
            "server_tool_use": null}})),
        event(json!({"type": "message_stop"})),
    ]
}

#[test]
fn anthropic_stream() {
    // [SRV-84]
    let mut expected = vec![
        message_start(),
        event(
            json!({"type": "content_block_start", "index": 0, "content_block": {"type": "text", "text": "", "citations": null}}),
        ),
        event(json!({"type": "ping"})),
        event(json!({"type": "content_block_delta", "index": 0, "delta": {"type": "text_delta", "text": "Hi"}})),
        event(json!({"type": "content_block_stop", "index": 0})),
    ];
    expected.extend(message_end("end_turn", 1));
    assert_eq!(events(json!({"kind": "anthropic.messages.stream", "chunks": ["Hi"]}), json!({"model": "m"})), expected);
}

#[test]
fn anthropic_stream_counts_the_joined_words_like_the_buffered_reply() {
    // [SRV-130]
    let end = events(
        json!({"kind": "anthropic.messages.stream", "chunks": ["Hello th", "ere wor", "ld"]}),
        json!({"model": "m"}),
    );
    let delta = end.iter().find(|(name, _)| name.as_deref() == Some("message_delta")).unwrap();
    assert_eq!(delta.1["usage"]["output_tokens"], 3);
}

#[test]
fn anthropic_stream_with_only_a_tool_call_has_no_text_block() {
    // [SRV-84, SRV-85]
    let mut expected = vec![
        message_start(),
        event(json!({"type": "ping"})),
        event(json!({"type": "content_block_start", "index": 0,
            "content_block": tool_use(json!({}))})),
        event(json!({"type": "content_block_delta", "index": 0,
            "delta": {"type": "input_json_delta", "partial_json": ""}})),
        event(json!({"type": "content_block_delta", "index": 0,
            "delta": {"type": "input_json_delta", "partial_json": "{\"city\":\"Tallinn\"}"}})),
        event(json!({"type": "content_block_stop", "index": 0})),
    ];
    expected.extend(message_end("tool_use", 0));
    assert_eq!(
        events(json!({"kind": "anthropic.messages.stream", "toolCalls": weather()}), json!({"model": "m"})),
        expected
    );
}

#[test]
fn finish_reason_sets_the_stop_reason() {
    // [SRV-84, SRV-85]
    let spec = json!({"kind": "anthropic.messages", "text": "Hi", "finishReason": "max_tokens"});
    assert_eq!(body(spec)["stop_reason"], "max_tokens");
}

#[test]
fn stream_finish_reason_reaches_the_message_delta() {
    // [SRV-84, SRV-85]
    let spec = json!({"kind": "anthropic.messages.stream", "chunks": ["Hi"], "finishReason": "max_tokens"});
    let delta = events(spec, json!({"model": "m"})).into_iter().find(|e| e.0.as_deref() == Some("message_delta"));
    assert_eq!(delta.unwrap().1["delta"]["stop_reason"], "max_tokens");
}
