//! Anthropic Messages wire format, buffered and streamed (<https://platform.claude.com/docs/en/api/messages/create>).
use mokksy_core::plan::{Frame, Plan};
use mokksy_core::registry::{Field, Fields, Registry};
use mokksy_core::request::Request;
use mokksy_core::spec::{
    error_of, model_of, optional_chunks, optional_text, str_of, tokens, tool_calls_of, ToolCall, ERROR_FIELDS,
};
use serde_json::{json, Value};

const MESSAGE_FIELDS: Fields = &[
    ("text", Field::Str),
    ("toolCalls", Field::Array),
    ("finishReason", Field::Str),
    ("model", Field::Str),
    ("messageId", Field::Str),
];
const STREAM_FIELDS: Fields = &[
    ("chunks", Field::Array),
    ("toolCalls", Field::Array),
    ("finishReason", Field::Str),
    ("model", Field::Str),
    ("messageId", Field::Str),
];

/// Adds the `anthropic.*` kinds to the registry.
pub fn register(r: &mut Registry) {
    r.add_checked("anthropic.messages", MESSAGE_FIELDS, buffered);
    r.add_checked("anthropic.messages.stream", STREAM_FIELDS, stream);
    r.add_checked("anthropic.error", ERROR_FIELDS, error);
}

/// <https://platform.claude.com/docs/en/api/errors>
fn error(spec: &Value, _: &Request, _: u64) -> Result<Plan, String> {
    let (status, message, kind) = error_of(spec, "anthropic.error")?;
    let kind = kind.unwrap_or(match status {
        401 => "authentication_error",
        402 => "billing_error",
        403 => "permission_error",
        404 => "not_found_error",
        409 => "conflict_error",
        413 => "request_too_large",
        429 => "rate_limit_error",
        504 => "timeout_error",
        529 => "overloaded_error",
        500.. => "api_error",
        _ => "invalid_request_error",
    });
    Ok(Plan::json(status, &json!({"type": "error", "error": {"type": kind, "message": message}})))
}

fn buffered(spec: &Value, req: &Request, id: u64) -> Result<Plan, String> {
    let calls = tool_calls_of(spec, "toolu", id)?;
    let text = optional_text(spec, &calls, "anthropic.messages")?;
    let mut body = message(spec, req.json(), id);
    body["content"] =
        text.map(text_block).into_iter().chain(calls.iter().map(|c| tool_use(c, c.arguments.clone()))).collect();
    body["stop_reason"] = json!(stop_reason(spec, &calls));
    body["usage"]["output_tokens"] = json!(text.map_or(0, tokens));
    Ok(Plan::json(200, &body))
}

fn stream(spec: &Value, req: &Request, id: u64) -> Result<Plan, String> {
    let calls = tool_calls_of(spec, "toolu", id)?;
    let chunks = optional_chunks(spec, &calls)?;
    // a reply that only calls tools has no text block
    let has_text = !chunks.is_empty() || calls.is_empty();

    let mut events = vec![event("message_start", json!({"message": message(spec, req.json(), id)}))];
    if has_text {
        events.push(block_start(0, text_block("")));
    }
    events.push(event("ping", json!({})));
    if has_text {
        events.extend(chunks.iter().map(|c| block_delta(0, json!({"type": "text_delta", "text": c}))));
        events.push(block_stop(0));
    }
    for (index, call) in (usize::from(has_text)..).zip(&calls) {
        events.push(block_start(index, tool_use(call, json!({}))));
        // like the real API: an empty delta first, then the arguments
        for json in [String::new(), call.arguments.to_string()] {
            events.push(block_delta(index, json!({"type": "input_json_delta", "partial_json": json})));
        }
        events.push(block_stop(index));
    }
    events.push(event(
        "message_delta",
        json!({
            "delta": {"stop_reason": stop_reason(spec, &calls), "stop_sequence": null, "stop_details": null,
                "container": null},
            "usage": {"input_tokens": 1, "output_tokens": tokens(&chunks.concat()), "output_tokens_details": null,
                "cache_creation_input_tokens": 0, "cache_read_input_tokens": 0, "server_tool_use": null}
        }),
    ));
    events.push(event("message_stop", json!({})));
    Ok(Plan::sse(events))
}

/// The message as a stream starts it: no content or stop reason yet.
/// Stubs may pin `messageId`; otherwise the id derives from the request counter.
fn message(spec: &Value, req: &Value, id: u64) -> Value {
    json!({
        "id": str_of(spec, "messageId").map_or_else(|| format!("msg_{id}"), String::from),
        "type": "message", "role": "assistant", "model": model_of(spec, req), "content": [],
        "stop_reason": null, "stop_sequence": null, "stop_details": null, "container": null, "diagnostics": null,
        "usage": {"input_tokens": 1, "output_tokens": 1, "output_tokens_details": null,
            "cache_creation_input_tokens": 0, "cache_read_input_tokens": 0, "cache_creation": null,
            "server_tool_use": null, "service_tier": null, "speed": null, "inference_geo": null}
    })
}

fn stop_reason<'a>(spec: &'a Value, calls: &[ToolCall]) -> &'a str {
    str_of(spec, "finishReason").unwrap_or(if calls.is_empty() { "end_turn" } else { "tool_use" })
}

fn text_block(text: &str) -> Value {
    json!({"type": "text", "text": text, "citations": null})
}

fn tool_use(call: &ToolCall, input: Value) -> Value {
    json!({"type": "tool_use", "id": call.id, "name": call.name, "input": input, "caller": {"type": "direct"}})
}

/// An SSE event whose `type` repeats its name.
fn event(name: &str, mut data: Value) -> Frame {
    data["type"] = json!(name);
    (Some(name.into()), data.to_string())
}

fn block_start(index: usize, block: Value) -> Frame {
    event("content_block_start", json!({"index": index, "content_block": block}))
}

fn block_delta(index: usize, delta: Value) -> Frame {
    event("content_block_delta", json!({"index": index, "delta": delta}))
}

fn block_stop(index: usize) -> Frame {
    event("content_block_stop", json!({"index": index}))
}
