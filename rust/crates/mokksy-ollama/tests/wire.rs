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
