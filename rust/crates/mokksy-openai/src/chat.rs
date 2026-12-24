//! `POST /v1/chat/completions`, buffered and streamed.
use mokksy_core::plan::{Frame, Plan};
use mokksy_core::registry::{Field, Fields};
use mokksy_core::request::Request;
use mokksy_core::spec::{model_of, now, optional_chunks, str_of, tokens, tool_calls_of, ToolCall};
use serde_json::{json, Value};

pub const FIELDS: Fields = &[
    ("text", Field::Str),
    ("toolCalls", Field::Array),
    ("finishReason", Field::Str),
    ("model", Field::Str),
    ("messageId", Field::Str),
];
pub const STREAM_FIELDS: Fields = &[
    ("chunks", Field::Array),
    ("toolCalls", Field::Array),
    ("finishReason", Field::Str),
    ("model", Field::Str),
    ("messageId", Field::Str),
];

pub fn completion(spec: &Value, req: &Request, id: u64) -> Result<Plan, String> {
    let calls = tool_calls_of(spec, "call", id)?;
    let text = str_of(spec, "text");
    if text.is_none() && calls.is_empty() {
        return Err("openai.chat needs `text` or `toolCalls`".into());
    }
    let mut message = json!({"role": "assistant", "content": text, "refusal": null});
    if !calls.is_empty() {
        message["tool_calls"] = calls.iter().map(|c| function_call(c, c.arguments.to_string())).collect();
    }
    let body = json!({
        "id": completion_id(spec, id), "object": "chat.completion", "created": now(), "model": model_of(spec, &req.body),
        "choices": [{"index": 0, "message": message, "logprobs": null, "finish_reason": finish_reason(spec, &calls)}],
        "usage": usage(text.map_or(0, tokens))
    });
    Ok(Plan::json(200, &body))
}

pub fn stream(spec: &Value, req: &Request, id: u64) -> Result<Plan, String> {
    let calls = tool_calls_of(spec, "call", id)?;
    let chunks = optional_chunks(spec, &calls)?;
    // one id and creation time for the whole stream, as the real API sends
    let base = json!({"id": completion_id(spec, id), "object": "chat.completion.chunk", "created": now(),
        "model": model_of(spec, &req.body)});
    let frame = |choices: Value| {
        let mut chunk = base.clone();
        chunk["choices"] = choices;
        chunk
    };
    let delta = |delta: Value, finish: Value| frame(json!([{"index": 0, "delta": delta, "finish_reason": finish}]));

    let mut events = vec![delta(json!({"role": "assistant", "content": ""}), Value::Null)];
    events.extend(chunks.iter().map(|c| delta(json!({"content": c}), Value::Null)));
    // like the real API: first the id and name, then the arguments
    for (i, call) in calls.iter().enumerate() {
        let mut start = function_call(call, String::new());
        start["index"] = json!(i);
        events.push(delta(json!({"tool_calls": [start]}), Value::Null));
        let arguments = json!({"index": i, "function": {"arguments": call.arguments.to_string()}});
        events.push(delta(json!({"tool_calls": [arguments]}), Value::Null));
    }
    events.push(delta(json!({}), json!(finish_reason(spec, &calls))));
    if req.body.pointer("/stream_options/include_usage") == Some(&Value::Bool(true)) {
        let mut last = frame(json!([]));
        last["usage"] = usage(tokens(&chunks.concat()));
        events.push(last);
    }

    let mut frames: Vec<Frame> = events.into_iter().map(|e| (None, e.to_string())).collect();
    frames.push((None, "[DONE]".into()));
    Ok(Plan::sse(frames))
}

fn completion_id(spec: &Value, id: u64) -> String {
    str_of(spec, "messageId").map_or_else(|| format!("chatcmpl-{id}"), String::from)
}

fn finish_reason<'a>(spec: &'a Value, calls: &[ToolCall]) -> &'a str {
    str_of(spec, "finishReason").unwrap_or(if calls.is_empty() { "stop" } else { "tool_calls" })
}

fn function_call(call: &ToolCall, arguments: String) -> Value {
    json!({"id": call.id, "type": "function", "function": {"name": call.name, "arguments": arguments}})
}

fn usage(completion_tokens: u64) -> Value {
    json!({"prompt_tokens": 1, "completion_tokens": completion_tokens, "total_tokens": 1 + completion_tokens})
}
