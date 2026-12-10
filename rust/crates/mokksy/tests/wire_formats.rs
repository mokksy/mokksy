//! The exact output of every OpenAI, Anthropic and Ollama response kind. Timestamps are zeroed.
use mokksy_core::registry::Plan;
use serde_json::{json, Value};

const ID: u64 = 7;

fn plan(spec: Value, request: Value) -> Plan {
    let kind = spec["kind"].as_str().unwrap().to_string();
    let registry = mokksy::default_registry();
    registry.check_fields(&kind, &spec).unwrap();
    registry.get(&kind).unwrap()(&spec, &request, ID).unwrap()
}

fn zero_time(mut v: Value) -> Value {
    for key in ["created", "created_at"] {
        if let Some(t) = v.get_mut(key) {
            *t = json!(0);
        }
    }
    v
}

fn parse(s: &str) -> Value {
    zero_time(serde_json::from_str(s).unwrap_or_else(|_| json!(s)))
}

fn body(spec: Value) -> Value {
    let Plan::Body { status: 200, body, .. } = plan(spec, json!({"model": "m"})) else { panic!("expected a 200 body") };
    parse(&body)
}

fn events(spec: Value, request: Value) -> Vec<(Option<String>, Value)> {
    let Plan::Sse(frames) = plan(spec, request) else { panic!("expected sse") };
    frames.into_iter().map(|(event, data)| (event, parse(&data))).collect()
}

fn lines(spec: Value) -> Vec<Value> {
    let Plan::Lines(lines) = plan(spec, json!({"model": "m"})) else { panic!("expected ndjson") };
    lines.iter().map(|l| parse(l)).collect()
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
fn openai_moderation_flags_only_the_given_categories() {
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

fn message(content: Value, stop: &str, tokens: u64) -> Value {
    json!({"id": "msg_7", "type": "message", "role": "assistant", "model": "m", "content": content,
        "stop_reason": stop, "stop_sequence": null, "usage": {"input_tokens": 1, "output_tokens": tokens}})
}

#[test]
fn anthropic_message() {
    // [SRV-84]
    assert_eq!(
        body(json!({"kind": "anthropic.messages", "text": "Hello there"})),
        message(json!([{"type": "text", "text": "Hello there"}]), "end_turn", 2)
    );
}

#[test]
fn anthropic_message_with_a_tool_call() {
    assert_eq!(
        body(json!({"kind": "anthropic.messages", "text": "Checking", "toolCalls": weather()})),
        message(
            json!([{"type": "text", "text": "Checking"},
                {"type": "tool_use", "id": "toolu_7_0", "name": "get_weather", "input": {"city": "Tallinn"}}]),
            "tool_use",
            1
        )
    );
}

fn event(data: Value) -> (Option<String>, Value) {
    (data["type"].as_str().map(String::from), data)
}

fn message_start() -> (Option<String>, Value) {
    event(json!({"type": "message_start", "message": {"id": "msg_7", "type": "message", "role": "assistant",
        "model": "m", "content": [], "stop_reason": null, "stop_sequence": null,
        "usage": {"input_tokens": 1, "output_tokens": 1}}}))
}

fn message_end(stop: &str, tokens: u64) -> [(Option<String>, Value); 2] {
    [
        event(json!({"type": "message_delta", "delta": {"stop_reason": stop, "stop_sequence": null},
            "usage": {"output_tokens": tokens}})),
        event(json!({"type": "message_stop"})),
    ]
}

#[test]
fn anthropic_stream() {
    let mut expected = vec![
        message_start(),
        event(json!({"type": "content_block_start", "index": 0, "content_block": {"type": "text", "text": ""}})),
        event(json!({"type": "ping"})),
        event(json!({"type": "content_block_delta", "index": 0, "delta": {"type": "text_delta", "text": "Hi"}})),
        event(json!({"type": "content_block_stop", "index": 0})),
    ];
    expected.extend(message_end("end_turn", 1));
    assert_eq!(events(json!({"kind": "anthropic.messages.stream", "chunks": ["Hi"]}), json!({"model": "m"})), expected);
}

#[test]
fn anthropic_stream_with_only_a_tool_call_has_no_text_block() {
    let mut expected = vec![
        message_start(),
        event(json!({"type": "ping"})),
        event(json!({"type": "content_block_start", "index": 0,
            "content_block": {"type": "tool_use", "id": "toolu_7_0", "name": "get_weather", "input": {}}})),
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

fn ollama(field: &str, value: Value, done: bool) -> Value {
    let mut v = json!({"model": "m", "created_at": 0, "done": done});
    v[field] = value;
    if done {
        let stats = json!({"done_reason": "stop", "total_duration": 1, "load_duration": 1, "prompt_eval_count": 1,
            "prompt_eval_duration": 1, "eval_count": 1, "eval_duration": 1});
        v.as_object_mut().unwrap().extend(stats.as_object().unwrap().clone());
    }
    v
}

fn said(text: &str) -> Value {
    json!({"role": "assistant", "content": text})
}

#[test]
fn ollama_chat() {
    // [SRV-86]
    assert_eq!(body(json!({"kind": "ollama.chat", "text": "Hi"})), ollama("message", said("Hi"), true));
}

#[test]
fn ollama_chat_stream_sends_tool_calls_before_the_final_line() {
    let calls = json!([{"function": {"name": "get_weather", "arguments": {"city": "Tallinn"}}}]);
    let with_calls = json!({"role": "assistant", "content": "", "tool_calls": calls});
    assert_eq!(
        lines(json!({"kind": "ollama.chat.stream", "chunks": ["Hi"], "toolCalls": calls})),
        vec![
            ollama("message", said(""), false),
            ollama("message", said("Hi"), false),
            ollama("message", with_calls, false),
            ollama("message", said(""), true),
        ]
    );
}

#[test]
fn ollama_generate() {
    assert_eq!(body(json!({"kind": "ollama.generate", "text": "Hi"})), ollama("response", json!("Hi"), true));
}

#[test]
fn ollama_generate_stream() {
    let mut last = ollama("response", json!(""), true);
    last["context"] = json!([1, 2, 3]);
    assert_eq!(
        lines(json!({"kind": "ollama.generate.stream", "chunks": ["Hi"]})),
        vec![ollama("response", json!(""), false), ollama("response", json!("Hi"), false), last]
    );
}

#[test]
fn ollama_embed() {
    assert_eq!(
        body(json!({"kind": "ollama.embed", "embeddings": [[0.5]]})),
        json!({"model": "m", "created_at": 0, "embeddings": [[0.5]], "total_duration": 1, "load_duration": 1,
            "prompt_eval_count": 1})
    );
}
