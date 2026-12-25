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
        "choices": [{"index": 0, "message": message, "logprobs": null, "finish_reason": finish}],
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
    // [SRV-80, SRV-81, SRV-130]
    let request = json!({"model": "m", "stream_options": {"include_usage": true}});
    let usage = json!({"id": "chatcmpl-7", "object": "chat.completion.chunk", "created": 0, "model": "m",
        "choices": [], "usage": {"prompt_tokens": 1, "completion_tokens": 1, "total_tokens": 2}});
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
    let v: Value = serde_json::from_slice(&body).unwrap();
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

#[test]
fn openai_responses_stream() {
    // [SRV-79]
    let frames = events(
        json!({"kind": "openai.responses.stream", "chunks": ["Hel", "lo"]}),
        json!({"model": "m", "stream": true}),
    );
    let names: Vec<&str> = frames.iter().map(|(event, _)| event.as_deref().unwrap()).collect();
    assert_eq!(
        names,
        [
            "response.created",
            "response.in_progress",
            "response.output_item.added",
            "response.content_part.added",
            "response.output_text.delta",
            "response.output_text.delta",
            "response.output_text.done",
            "response.content_part.done",
            "response.output_item.done",
            "response.completed",
        ]
    );
    for (i, (event, data)) in frames.iter().enumerate() {
        assert_eq!(event.as_deref(), data["type"].as_str());
        assert_eq!(data["sequence_number"], i);
    }
    for (_, data) in &frames[2..9] {
        let item_id = data.get("item_id").unwrap_or(&data["item"]["id"]);
        assert_eq!(item_id, "msg_7");
        assert_eq!(data["output_index"], 0);
        if data.get("content_index").is_some() {
            assert_eq!(data["content_index"], 0);
        }
    }
    for (_, data) in &frames[..2] {
        assert_eq!(data["response"]["status"], "in_progress");
        assert_eq!(data["response"]["output"], json!([]));
        assert_eq!(data["response"]["usage"], Value::Null);
    }
    let done = &frames[9].1["response"];
    assert_eq!(done["status"], "completed");
    assert!(done["usage"].is_object());
    assert_eq!(done["output"][0]["content"][0]["text"], "Hello");
    assert_eq!(done["created_at"], frames[0].1["response"]["created_at"]);
}

fn function_call_item(arguments: &str, status: &str) -> Value {
    json!({"id": "fc_7_0", "type": "function_call", "call_id": "call_7_0", "name": "get_weather",
        "arguments": arguments, "status": status})
}

const ARGUMENTS: &str = "{\"city\":\"Tallinn\"}";

#[test]
fn openai_responses_with_a_tool_call() {
    // [SRV-85]
    let v = body(json!({"kind": "openai.responses", "toolCalls": weather()}));
    assert_eq!(v["output"], json!([function_call_item(ARGUMENTS, "completed")]));
    assert_eq!(v["usage"]["output_tokens"], 0);

    let v = body(json!({"kind": "openai.responses", "text": "Checking", "toolCalls": weather()}));
    assert_eq!(v["output"][0]["type"], "message");
    assert_eq!(v["output"][1], function_call_item(ARGUMENTS, "completed"));
}

#[test]
fn openai_responses_needs_text_or_tool_calls() {
    // [SRV-85]
    for spec in [json!({"kind": "openai.responses"}), json!({"kind": "openai.responses", "toolCalls": []})] {
        let encode = registry().get("openai.responses").unwrap();
        let error = encode(&spec, &testing::request(json!({"model": "m"})), testing::ID).err().unwrap();
        assert!(error.contains("`text` or `toolCalls`"), "{error}");
    }
}

#[test]
fn openai_responses_stream_with_a_tool_call() {
    // [SRV-79, SRV-85]
    let frames = events(
        json!({"kind": "openai.responses.stream", "toolCalls": weather()}),
        json!({"model": "m", "stream": true}),
    );
    let names: Vec<&str> = frames.iter().map(|(event, _)| event.as_deref().unwrap()).collect();
    assert_eq!(
        names,
        [
            "response.created",
            "response.in_progress",
            "response.output_item.added",
            "response.function_call_arguments.delta",
            "response.function_call_arguments.done",
            "response.output_item.done",
            "response.completed",
        ]
    );
    assert_eq!(frames[2].1["item"], function_call_item("", "in_progress"));
    assert_eq!(frames[3].1["delta"], ARGUMENTS);
    assert_eq!(
        (frames[4].1["arguments"].as_str(), frames[4].1["name"].as_str()),
        (Some(ARGUMENTS), Some("get_weather"))
    );
    for (i, (_, data)) in frames.iter().enumerate() {
        assert_eq!(data["sequence_number"], i);
    }
    for (_, data) in &frames[2..6] {
        assert_eq!(data["output_index"], 0);
    }
    assert_eq!(frames[6].1["response"]["output"], json!([function_call_item(ARGUMENTS, "completed")]));
}

#[test]
fn openai_responses_stream_puts_tool_calls_after_the_message() {
    // [SRV-79, SRV-85]
    let frames = events(
        json!({"kind": "openai.responses.stream", "chunks": ["Hi"], "toolCalls": weather()}),
        json!({"model": "m", "stream": true}),
    );
    let added: Vec<_> = frames
        .iter()
        .filter(|(event, _)| event.as_deref() == Some("response.output_item.added"))
        .map(|(_, data)| (data["output_index"].as_u64().unwrap(), data["item"]["type"].as_str().unwrap()))
        .collect();
    assert_eq!(added, [(0, "message"), (1, "function_call")]);
    assert_eq!(frames.last().unwrap().1["response"]["output"].as_array().unwrap().len(), 2);
}

#[test]
fn openai_responses_counts_only_the_text_of_list_input() {
    // [SRV-130]
    let request = json!({"instructions": "be brief", "input": [
        {"type": "message", "role": "user", "content": [{"type": "input_text", "text": "hello there"}]},
        {"role": "user", "content": "again"},
        {"type": "function_call", "call_id": "c1", "name": "get_weather", "arguments": "{}"},
        {"type": "function_call_output", "call_id": "c1", "output": "sunny"}]});
    let v = response_to(json!({"kind": "openai.responses", "text": "Hi"}), request);
    assert_eq!(v["usage"]["input_tokens"], 6);
}

#[test]
fn openai_responses_repeats_the_request_settings() {
    // [SRV-82]
    let settings = json!({"tools": [{"type": "function", "name": "get_weather", "parameters": {}, "strict": true}],
        "tool_choice": "required", "parallel_tool_calls": false, "temperature": 0.25, "top_p": 0.5});
    let v = response_to(json!({"kind": "openai.responses", "toolCalls": weather()}), settings.clone());
    for (key, value) in settings.as_object().unwrap() {
        assert_eq!(&v[key], value, "{key}");
    }
    let v = response_to(json!({"kind": "openai.responses", "text": "Hi"}), json!({"temperature": null}));
    let expected = [json!([]), json!("auto"), json!(true), json!(1.0), json!(1.0)];
    for (key, value) in ["tools", "tool_choice", "parallel_tool_calls", "temperature", "top_p"].iter().zip(expected) {
        assert_eq!(v[key], value, "{key}");
    }
}

#[test]
fn openai_chat_stream_keeps_one_id_and_creation_time() {
    // [SRV-80]
    let spec = json!({"kind": "openai.chat.stream", "chunks": ["a", "b"]});
    let frames = testing::frames(testing::plan(&registry(), spec, json!({"model": "m"})));
    let stamps: std::collections::HashSet<String> = frames
        .iter()
        .filter_map(|(_, data)| serde_json::from_str::<Value>(data).ok())
        .map(|v| format!("{} {}", v["id"], v["created"]))
        .collect();
    assert_eq!(stamps.len(), 1, "{stamps:?}");
}

#[test]
fn openai_responses_stream_with_empty_chunks_has_no_message() {
    // [SRV-79, SRV-85]
    let frames = events(
        json!({"kind": "openai.responses.stream", "chunks": [], "toolCalls": weather()}),
        json!({"model": "m", "stream": true}),
    );
    let output = &frames.last().unwrap().1["response"]["output"];
    assert_eq!(output, &json!([function_call_item(ARGUMENTS, "completed")]));
}

fn response_to(spec: Value, request: Value) -> Value {
    let Plan::Body { body, .. } = testing::plan(&registry(), spec, request) else { panic!("expected a body") };
    testing::parse(&body)
}
