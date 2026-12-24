//! `POST /v1/responses`, buffered and streamed.
use mokksy_core::plan::Plan;
use mokksy_core::registry::{Field, Fields};
use mokksy_core::request::Request;
use mokksy_core::spec::{model_of, now, optional_chunks, str_of, tokens, tool_calls_of, ToolCall};
use serde_json::{json, Value};

pub const FIELDS: Fields = &[("text", Field::Str), ("toolCalls", Field::Array), ("model", Field::Str)];
pub const STREAM_FIELDS: Fields = &[("chunks", Field::Array), ("toolCalls", Field::Array), ("model", Field::Str)];

/// An SSE event before it gets its `type` and `sequence_number`.
type Event = (&'static str, Value);

pub fn buffered(spec: &Value, req: &Request, id: u64) -> Result<Plan, String> {
    let calls = tool_calls_of(spec, "call", id)?;
    let text = str_of(spec, "text");
    if text.is_none() && calls.is_empty() {
        return Err("openai.responses needs `text` or `toolCalls`".into());
    }
    let response = completed(in_progress(spec, &req.body, id), &req.body, id, text, &calls);
    Ok(Plan::json(200, &response))
}

pub fn stream(spec: &Value, req: &Request, id: u64) -> Result<Plan, String> {
    let calls = tool_calls_of(spec, "call", id)?;
    let chunks = optional_chunks(spec, &calls)?;
    // tool calls alone make a response without a message
    let text = (!chunks.is_empty() || calls.is_empty()).then(|| chunks.concat());

    let started = in_progress(spec, &req.body, id);
    let mut events = vec![
        ("response.created", json!({"response": started})),
        ("response.in_progress", json!({"response": started})),
    ];
    if let Some(text) = &text {
        events.extend(message_events(id, &chunks, text));
    }
    let first_call = usize::from(text.is_some());
    for (i, call) in calls.iter().enumerate() {
        events.extend(call_events(id, first_call + i, i, call));
    }
    let done = completed(started, &req.body, id, text.as_deref(), &calls);
    events.push(("response.completed", json!({"response": done})));

    let frames = events.into_iter().enumerate().map(|(i, (name, mut data))| {
        data["type"] = json!(name);
        data["sequence_number"] = json!(i);
        (Some(name.to_string()), data.to_string())
    });
    Ok(Plan::sse(frames.collect()))
}

/// The `response` object before it has any output. Tool and sampling settings repeat the request's.
fn in_progress(spec: &Value, req: &Value, id: u64) -> Value {
    let setting = |key: &str, default: Value| req.get(key).filter(|v| !v.is_null()).cloned().unwrap_or(default);
    json!({
        "id": format!("resp_{id:x}"), "object": "response", "created_at": now(), "status": "in_progress",
        "model": model_of(spec, req), "instructions": req["instructions"],
        "max_output_tokens": req["max_output_tokens"],
        "temperature": setting("temperature", json!(1.0)), "top_p": setting("top_p", json!(1.0)),
        "tools": setting("tools", json!([])), "tool_choice": setting("tool_choice", json!("auto")),
        "parallel_tool_calls": setting("parallel_tool_calls", json!(true)), "truncation": "disabled",
        "error": null, "incomplete_details": null, "metadata": null, "output": [], "usage": null
    })
}

/// `response` with its output items, the message (if there is text) then the tool calls, and the token usage.
fn completed(mut response: Value, req: &Value, id: u64, text: Option<&str>, calls: &[ToolCall]) -> Value {
    let message = text.map(|t| message_item(id, "completed", json!([output_text(t)])));
    let items = calls.iter().enumerate().map(|(i, c)| call_item(id, i, c, &c.arguments.to_string(), "completed"));
    let input = input_tokens(&req["input"]) + input_tokens(&req["instructions"]);
    let output = text.map_or(0, tokens);
    response["status"] = json!("completed");
    response["output"] = message.into_iter().chain(items).collect();
    response["usage"] = json!({
        "input_tokens": input, "input_tokens_details": {"cached_tokens": 0, "cache_write_tokens": 0},
        "output_tokens": output, "output_tokens_details": {"reasoning_tokens": output / 3},
        "total_tokens": input + output
    });
    response
}

/// Words of the text in `input` or `instructions`: bare strings and the `text`, `content` and `output` of items.
/// Roles, types, ids and URLs are not counted.
fn input_tokens(input: &Value) -> u64 {
    match input {
        Value::String(s) => tokens(s),
        Value::Array(items) => items.iter().map(input_tokens).sum(),
        Value::Object(item) => {
            ["text", "content", "output"].iter().filter_map(|k| item.get(*k)).map(input_tokens).sum()
        }
        _ => 0,
    }
}

/// The events of the text message, always the first output item.
fn message_events(id: u64, chunks: &[String], text: &str) -> Vec<Event> {
    let item_id = message_id(id);
    // the fields that address the message's only content part, plus `rest`
    let part = |mut rest: Value| {
        rest["item_id"] = json!(item_id);
        rest["output_index"] = json!(0);
        rest["content_index"] = json!(0);
        rest
    };
    let mut events = vec![
        ("response.output_item.added", json!({"output_index": 0, "item": message_item(id, "in_progress", json!([]))})),
        ("response.content_part.added", part(json!({"part": output_text("")}))),
    ];
    events.extend(chunks.iter().map(|c| ("response.output_text.delta", part(json!({"delta": c, "logprobs": []})))));
    events.extend([
        ("response.output_text.done", part(json!({"text": text, "logprobs": []}))),
        ("response.content_part.done", part(json!({"part": output_text(text)}))),
        (
            "response.output_item.done",
            json!({"output_index": 0, "item": message_item(id, "completed", json!([output_text(text)]))}),
        ),
    ]);
    events
}

/// The events of the `i`th tool call, like the real API: the item without arguments, the arguments, the finished item.
fn call_events(id: u64, output_index: usize, i: usize, call: &ToolCall) -> [Event; 4] {
    let (item_id, arguments) = (item_id_of_call(id, i), call.arguments.to_string());
    let item = |arguments: &str, status| json!({"output_index": output_index, "item": call_item(id, i, call, arguments, status)});
    [
        ("response.output_item.added", item("", "in_progress")),
        (
            "response.function_call_arguments.delta",
            json!({"item_id": item_id, "output_index": output_index, "delta": arguments}),
        ),
        (
            "response.function_call_arguments.done",
            json!({"item_id": item_id, "output_index": output_index, "name": call.name, "arguments": arguments}),
        ),
        ("response.output_item.done", item(&arguments, "completed")),
    ]
}

fn message_id(id: u64) -> String {
    format!("msg_{id:x}")
}

/// Item id of the `i`th tool call; the client answers with its `call_id`, not this.
fn item_id_of_call(id: u64, i: usize) -> String {
    format!("fc_{id:x}_{i}")
}

fn message_item(id: u64, status: &str, content: Value) -> Value {
    json!({"id": message_id(id), "type": "message", "role": "assistant", "status": status, "content": content})
}

fn output_text(text: &str) -> Value {
    json!({"type": "output_text", "text": text, "annotations": []})
}

fn call_item(id: u64, i: usize, call: &ToolCall, arguments: &str, status: &str) -> Value {
    json!({"id": item_id_of_call(id, i), "type": "function_call", "call_id": call.id, "name": call.name,
        "arguments": arguments, "status": status})
}
