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

/// `words`: the token count of the last line; `None` for the lines before it.
fn ollama(field: &str, value: Value, words: Option<u64>) -> Value {
    let done = words.is_some();
    let mut v = json!({"model": "m", "created_at": 0, "done": done});
    v[field] = value;
    if done {
        let stats = json!({"done_reason": "stop", "total_duration": 1, "load_duration": 1, "prompt_eval_count": 1,
            "prompt_eval_duration": 1, "eval_count": words, "eval_duration": 1});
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
    assert_eq!(body(json!({"kind": "ollama.chat", "text": "Hi"})), ollama("message", said("Hi"), Some(1)));
}

#[test]
fn ollama_chat_stream_sends_tool_calls_before_the_final_line() {
    // [SRV-86]
    let with_calls = json!({"role": "assistant", "content": "", "tool_calls": raw()});
    assert_eq!(
        lines(json!({"kind": "ollama.chat.stream", "chunks": ["Hi"], "toolCalls": weather()})),
        vec![
            ollama("message", said(""), None),
            ollama("message", said("Hi"), None),
            ollama("message", with_calls, None),
            ollama("message", said(""), Some(1)),
        ]
    );
}

#[test]
fn ollama_generate() {
    // [SRV-86]
    assert_eq!(body(json!({"kind": "ollama.generate", "text": "Hi"})), ollama("response", json!("Hi"), Some(1)));
}

#[test]
fn ollama_generate_stream() {
    // [SRV-86]
    let mut last = ollama("response", json!(""), Some(1));
    last["context"] = json!([1, 2, 3]);
    assert_eq!(
        lines(json!({"kind": "ollama.generate.stream", "chunks": ["Hi"]})),
        vec![ollama("response", json!(""), None), ollama("response", json!("Hi"), None), last]
    );
}

#[test]
fn ollama_embed() {
    // [SRV-86]
    assert_eq!(
        body(json!({"kind": "ollama.embed", "embeddings": [[0.5]]})),
        json!({"model": "m", "embeddings": [[0.5]], "total_duration": 1, "load_duration": 1,
            "prompt_eval_count": 1})
    );
}

fn raw() -> Value {
    json!([{"function": {"index": 0, "name": "get_weather", "arguments": {"city": "Tallinn"}}}])
}

fn weather() -> Value {
    json!([{"name": "get_weather", "arguments": {"city": "Tallinn"}}])
}

#[test]
fn ollama_chat_renders_canonical_tool_calls() {
    // [SRV-85, SRV-86]
    let message = json!({"role": "assistant", "content": "", "tool_calls": raw()});
    assert_eq!(body(json!({"kind": "ollama.chat", "toolCalls": weather()})), ollama("message", message, Some(0)));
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
    let mut last = ollama("response", json!(""), Some(0));
    last["done_reason"] = json!("length");
    last["context"] = json!([1, 2, 3]);
    assert_eq!(lines(json!({"kind": "ollama.generate.stream", "chunks": [], "finishReason": "length"}))[1], last);
    assert_eq!(body(json!({"kind": "ollama.chat", "text": "Hi", "finishReason": "length"}))["done_reason"], "length");
    assert_eq!(body(json!({"kind": "ollama.generate", "text": "Hi"}))["done_reason"], "stop");
}

#[test]
fn ollama_chat_stream_renders_canonical_tool_calls() {
    // [SRV-85, SRV-86]
    let with_calls = json!({"role": "assistant", "content": "", "tool_calls": raw()});
    let got = lines(json!({"kind": "ollama.chat.stream", "chunks": ["Hi"], "toolCalls": weather()}));
    assert_eq!(got[2], ollama("message", with_calls, None));
}

#[test]
fn ollama_preserves_optional_tool_call_ids() {
    // [SRV-85, SRV-86]
    let calls = json!([{"name": "a", "id": "call-1"}, {"name": "b"}]);
    let expected = json!([
        {"id": "call-1", "function": {"index": 0, "name": "a", "arguments": {}}},
        {"function": {"index": 1, "name": "b", "arguments": {}}}
    ]);
    let response = body(json!({"kind": "ollama.chat", "toolCalls": calls}));
    assert_eq!(response["message"]["tool_calls"], expected);
    let stream = lines(json!({"kind": "ollama.chat.stream", "chunks": [], "toolCalls": calls}));
    assert_eq!(stream[1]["message"]["tool_calls"], expected);
}

#[test]
fn ollama_rejects_non_string_tool_call_ids() {
    // [SRV-85, SRV-86]
    let spec = json!({"kind": "ollama.chat", "toolCalls": [{"name": "a", "id": 7}]});
    let error = registry().get("ollama.chat").unwrap()(&spec, &testing::request(json!({})), 7).err().unwrap();
    assert_eq!(error, "tool call `id` must be a string");
}

#[test]
fn ollama_chat_stream_with_only_a_tool_call_needs_no_chunks() {
    // [SRV-85, SRV-86]
    let got = lines(json!({"kind": "ollama.chat.stream", "toolCalls": weather()}));
    assert_eq!(got, lines(json!({"kind": "ollama.chat.stream", "chunks": [], "toolCalls": weather()})));
}

#[test]
fn ollama_eval_count_is_the_words_of_the_whole_reply() {
    // [SRV-130]
    let chunks = json!(["Hello th", "ere wor", "ld"]);
    for (kind, field, value) in [
        ("ollama.chat", "text", json!("Hello there world")),
        ("ollama.generate", "text", json!("Hello there world")),
        ("ollama.chat.stream", "chunks", chunks.clone()),
        ("ollama.generate.stream", "chunks", chunks),
    ] {
        let mut spec = json!({"kind": kind});
        spec[field] = value;
        let last = if field == "text" { body(spec) } else { lines(spec).pop().unwrap() };
        assert_eq!(last["eval_count"], 3, "{kind}");
    }
}
