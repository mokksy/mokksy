//! The exact output of every OpenAI response kind. Timestamps are zeroed.
use mokksy_core::plan::Plan;
use mokksy_core::registry::Registry;
use mokksy_core::testing;
use serde_json::{json, Value};

fn registry() -> Registry {
    let mut r = Registry::core();
    mokksy_openai::register(&mut r);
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

fn completion(message: Value, finish: &str, words: u64) -> Value {
    json!({"id": "chatcmpl-7", "object": "chat.completion", "created": 0, "model": "m",
        "choices": [{"index": 0, "message": message, "finish_reason": finish}],
        "usage": {"prompt_tokens": 1, "completion_tokens": words, "total_tokens": 1 + words}})
}

#[test]
fn openai_chat() {
    // [SRV-80]
    assert_eq!(
        body(json!({"kind": "openai.chat", "text": "Hello there"})),
        completion(json!({"role": "assistant", "content": "Hello there", "refusal": null}), "stop", 2)
    );
}

#[test]
fn openai_chat_with_a_tool_call() {
    // [SRV-85]
    let call = json!({"id": "call_7_0", "type": "function",
        "function": {"name": "get_weather", "arguments": "{\"city\":\"Tallinn\"}"}});
    assert_eq!(
        body(json!({"kind": "openai.chat", "toolCalls": weather()})),
        completion(
            json!({"role": "assistant", "content": null, "refusal": null, "tool_calls": [call]}),
            "tool_calls",
            0
        )
    );
}

fn chunk(delta: Value, finish: Value) -> (Option<String>, Value) {
    let v = json!({"id": "chatcmpl-7", "object": "chat.completion.chunk", "created": 0, "model": "m",
        "choices": [{"index": 0, "delta": delta, "finish_reason": finish}]});
    (None, v)
}

#[test]
fn openai_chat_stream_with_usage() {
    // [SRV-80, SRV-81]
    let request = json!({"model": "m", "stream_options": {"include_usage": true}});
    let usage = json!({"id": "chatcmpl-7", "object": "chat.completion.chunk", "created": 0, "model": "m",
        "choices": [], "usage": {"prompt_tokens": 1, "completion_tokens": 2, "total_tokens": 3}});
    assert_eq!(
        events(json!({"kind": "openai.chat.stream", "chunks": ["Hel", "lo"]}), request),
        vec![
            chunk(json!({"role": "assistant", "content": ""}), Value::Null),
            chunk(json!({"content": "Hel"}), Value::Null),
            chunk(json!({"content": "lo"}), Value::Null),
            chunk(json!({}), json!("stop")),
            (None, usage),
            (None, json!("[DONE]")),
        ]
    );
}

#[test]
fn openai_chat_stream_with_a_tool_call() {
    // [SRV-80, SRV-85]
    let start = json!({"index": 0, "id": "call_7_0", "type": "function",
        "function": {"name": "get_weather", "arguments": ""}});
    let arguments = json!({"index": 0, "function": {"arguments": "{\"city\":\"Tallinn\"}"}});
    assert_eq!(
        events(json!({"kind": "openai.chat.stream", "toolCalls": weather()}), json!({"model": "m"})),
        vec![
            chunk(json!({"role": "assistant", "content": ""}), Value::Null),
            chunk(json!({"tool_calls": [start]}), Value::Null),
            chunk(json!({"tool_calls": [arguments]}), Value::Null),
            chunk(json!({}), json!("tool_calls")),
            (None, json!("[DONE]")),
        ]
    );
}

#[test]
fn openai_embeddings() {
    // [SRV-82]
    assert_eq!(
        body(json!({"kind": "openai.embeddings", "embeddings": [[0.5], [0.25]]})),
        json!({"object": "list", "model": "m", "usage": {"prompt_tokens": 2, "total_tokens": 2}, "data": [
            {"object": "embedding", "index": 0, "embedding": [0.5]},
            {"object": "embedding", "index": 1, "embedding": [0.25]}]})
    );
}

#[test]
fn openai_embeddings_as_base64_when_requested() {
    // [SRV-82]
    use base64::{engine::general_purpose::STANDARD, Engine};
    let spec = json!({"kind": "openai.embeddings", "embeddings": [[0.5, -1.25]]});
    let Plan::Body { body, .. } = testing::plan(&registry(), spec, json!({"encoding_format": "base64"})) else {
        panic!("expected a body")
    };
    let v: Value = serde_json::from_str(&body).unwrap();
    let bytes = STANDARD.decode(v["data"][0]["embedding"].as_str().unwrap()).unwrap();
    let floats: Vec<f32> = bytes.chunks(4).map(|b| f32::from_le_bytes(b.try_into().unwrap())).collect();
    assert_eq!(floats, [0.5, -1.25]);
}

#[test]
fn openai_moderation_flags_only_the_given_categories() {
    // [SRV-82]
    let v = body(json!({"kind": "openai.moderation", "flagged": true,
        "categories": [{"name": "violence", "score": 0.9, "inputTypes": ["text"]}]}));
    let result = &v["results"][0];
    assert_eq!((v["id"].as_str(), result["flagged"].as_bool()), (Some("modr-7"), Some(true)));
    assert_eq!(result["categories"].as_object().unwrap().len(), 13);
    let flagged: Vec<_> = result["categories"].as_object().unwrap().iter().filter(|c| c.1 == true).collect();
    assert_eq!(flagged.len(), 1);
    assert_eq!(result["category_scores"]["violence"], 0.9);
    assert_eq!(result["category_applied_input_types"]["violence"], json!(["text"]));
}

#[test]
fn openai_responses() {
    // [SRV-82]
    let v = body(json!({"kind": "openai.responses", "text": "Hi"}));
    assert_eq!((v["id"].as_str(), v["status"].as_str()), (Some("resp_7"), Some("completed")));
    assert_eq!(
        v["output"],
        json!([{"id": "msg_7", "type": "message", "role": "assistant", "status": "completed",
            "content": [{"type": "output_text", "text": "Hi", "annotations": []}]}])
    );
}
