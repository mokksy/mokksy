//! The exact output of every Ollama response kind. Timestamps are zeroed.
use mokksy_core::registry::Registry;
use mokksy_core::testing;
use serde_json::{json, Value};

fn registry() -> Registry {
    let mut r = Registry::core();
    mokksy_ollama::register(&mut r);
    r
}

fn body(spec: Value) -> Value {
    testing::body(&registry(), spec)
}

fn lines(spec: Value) -> Vec<Value> {
    testing::lines(&registry(), spec)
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
    // [SRV-86]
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
    // [SRV-86]
    assert_eq!(body(json!({"kind": "ollama.generate", "text": "Hi"})), ollama("response", json!("Hi"), true));
}

#[test]
fn ollama_generate_stream() {
    // [SRV-86]
    let mut last = ollama("response", json!(""), true);
    last["context"] = json!([1, 2, 3]);
    assert_eq!(
        lines(json!({"kind": "ollama.generate.stream", "chunks": ["Hi"]})),
        vec![ollama("response", json!(""), false), ollama("response", json!("Hi"), false), last]
    );
}

#[test]
fn ollama_embed() {
    // [SRV-86]
    assert_eq!(
        body(json!({"kind": "ollama.embed", "embeddings": [[0.5]]})),
        json!({"model": "m", "created_at": 0, "embeddings": [[0.5]], "total_duration": 1, "load_duration": 1,
            "prompt_eval_count": 1})
    );
}

fn weather() -> Value {
    json!([{"name": "get_weather", "arguments": {"city": "Tallinn"}}])
}

#[test]
fn ollama_chat_renders_canonical_tool_calls() {
    // [SRV-85, SRV-86]
    let raw = json!([{"function": {"name": "get_weather", "arguments": {"city": "Tallinn"}}}]);
    let message = json!({"role": "assistant", "content": "", "tool_calls": raw});
    let expected = ollama("message", message, true);
    assert_eq!(body(json!({"kind": "ollama.chat", "toolCalls": weather()})), expected);
    assert_eq!(body(json!({"kind": "ollama.chat", "toolCalls": raw})), expected);
}

#[test]
fn ollama_chat_needs_text_or_tool_calls() {
    // [SRV-86]
    let spec = json!({"kind": "ollama.chat"});
    let err = registry().get("ollama.chat").unwrap()(&spec, &testing::request(json!({})), 7).err().unwrap();
    assert_eq!(err, "ollama.chat needs `text` or `toolCalls`");
}

#[test]
fn ollama_finish_reason_becomes_done_reason() {
    // [SRV-85, SRV-86]
    let mut last = ollama("response", json!(""), true);
    last["done_reason"] = json!("length");
    last["context"] = json!([1, 2, 3]);
    assert_eq!(lines(json!({"kind": "ollama.generate.stream", "chunks": [], "finishReason": "length"}))[1], last);
    assert_eq!(body(json!({"kind": "ollama.chat", "text": "Hi", "finishReason": "length"}))["done_reason"], "length");
    assert_eq!(body(json!({"kind": "ollama.generate", "text": "Hi"}))["done_reason"], "stop");
}

#[test]
fn ollama_chat_stream_renders_canonical_tool_calls() {
    // [SRV-85, SRV-86]
    let raw = json!([{"function": {"name": "get_weather", "arguments": {"city": "Tallinn"}}}]);
    let with_calls = json!({"role": "assistant", "content": "", "tool_calls": raw});
    let got = lines(json!({"kind": "ollama.chat.stream", "chunks": ["Hi"], "toolCalls": weather()}));
    assert_eq!(got[2], ollama("message", with_calls, false));
}

#[test]
fn ollama_rejects_a_tool_call_id_and_mixed_shapes() {
    // [SRV-85, SRV-86]
    let reject = |calls: Value| {
        let spec = json!({"kind": "ollama.chat", "toolCalls": calls});
        registry().get("ollama.chat").unwrap()(&spec, &testing::request(json!({})), 7).err().unwrap()
    };
    assert_eq!(reject(json!([{"name": "a", "id": "x"}])), "Ollama tool calls have no `id`");
    // the raw wire shape passes through unchanged, `id` included (LangChain4j reads it)
    let raw_with_id = json!([{"id": "x", "function": {"name": "a", "arguments": {}}}]);
    let got = testing::body(&registry(), json!({"kind": "ollama.chat", "toolCalls": raw_with_id.clone()}));
    assert_eq!(got["message"]["tool_calls"], raw_with_id);
    let mixed = json!([{"name": "a"}, {"function": {"name": "b", "arguments": {}}}]);
    assert!(reject(mixed).contains("mixes"));
}
