//! Anthropic Messages wire format.
use mokksy_core::plan::Plan;
use mokksy_core::registry::{Field, Registry};
use mokksy_core::spec::{aliased, chunks_of, model_of, str_of, tokens, tool_calls_of, ToolCall};
use serde_json::{json, Value};

const MESSAGE_FIELDS: &[(&str, Field)] = &[
    ("text", Field::Str),
    ("toolCalls", Field::Array),
    ("finishReason", Field::Str),
    ("stopReason", Field::Alias("finishReason")),
    ("model", Field::Str),
    ("messageId", Field::Str),
];
const STREAM_FIELDS: &[(&str, Field)] = &[
    ("chunks", Field::Array),
    ("toolCalls", Field::Array),
    ("finishReason", Field::Str),
    ("stopReason", Field::Alias("finishReason")),
    ("model", Field::Str),
    ("messageId", Field::Str),
];

/// Stubs may pin `messageId`; otherwise it derives from the request counter.
fn msg_id(spec: &Value, id: u64) -> String {
    str_of(spec, "messageId").map_or_else(|| format!("msg_{id}"), String::from)
}

/// `finishReason`, or its deprecated alias `stopReason`.
fn stop_reason<'a>(spec: &'a Value, calls: &[ToolCall]) -> Result<&'a str, String> {
    let given = aliased(spec, "finishReason", "stopReason")?.and_then(Value::as_str);
    Ok(given.unwrap_or(if calls.is_empty() { "end_turn" } else { "tool_use" }))
}

fn tool_use(call: &ToolCall, input: Value) -> Value {
    json!({"type": "tool_use", "id": call.id, "name": call.name, "input": input})
}

pub fn register(r: &mut Registry) {
    r.add_checked("anthropic.messages", MESSAGE_FIELDS, |spec, req, id| {
        let calls = tool_calls_of(spec, "toolu", id)?;
        let text = str_of(spec, "text");
        if text.is_none() && calls.is_empty() {
            return Err("anthropic.messages needs `text` or `toolCalls`".into());
        }
        let mut content: Vec<Value> = text.iter().map(|t| json!({"type": "text", "text": t})).collect();
        content.extend(calls.iter().map(|c| tool_use(c, c.arguments.clone())));
        let body = json!({
            "id": msg_id(spec, id), "type": "message", "role": "assistant", "model": model_of(spec, &req.body),
            "content": content,
            "stop_reason": stop_reason(spec, &calls)?, "stop_sequence": null,
            "usage": {"input_tokens": 1, "output_tokens": text.map_or(0, tokens)}
        });
        Ok(Plan::json(200, &body))
    });
    r.add_checked("anthropic.messages.stream", STREAM_FIELDS, |spec, req, id| {
        let calls = tool_calls_of(spec, "toolu", id)?;
        let chunks = if spec.get("chunks").is_none() && !calls.is_empty() { Vec::new() } else { chunks_of(spec)? };
        let model = model_of(spec, &req.body);
        let ev = |name: &str, v: Value| (Some(name.to_string()), v.to_string());
        let block_start = |index: usize, block: Value| {
            ev("content_block_start", json!({"type": "content_block_start", "index": index, "content_block": block}))
        };
        let block_delta = |index: usize, delta: Value| {
            ev("content_block_delta", json!({"type": "content_block_delta", "index": index, "delta": delta}))
        };
        let block_stop =
            |index: usize| ev("content_block_stop", json!({"type": "content_block_stop", "index": index}));
        let mut f = vec![ev("message_start", json!({"type": "message_start", "message": {"id": msg_id(spec, id), "type": "message", "role": "assistant",
            "model": model, "content": [], "stop_reason": null, "stop_sequence": null, "usage": {"input_tokens": 1, "output_tokens": 1}}}))];
        // a reply that only calls tools has no text block
        let has_text = !chunks.is_empty() || calls.is_empty();
        if has_text {
            f.push(block_start(0, json!({"type": "text", "text": ""})));
        }
        f.push(ev("ping", json!({"type": "ping"})));
        if has_text {
            f.extend(chunks.iter().map(|c| block_delta(0, json!({"type": "text_delta", "text": c}))));
            f.push(block_stop(0));
        }
        for (i, call) in calls.iter().enumerate() {
            let index = i + usize::from(has_text);
            f.push(block_start(index, tool_use(call, json!({}))));
            f.push(block_delta(index, json!({"type": "input_json_delta", "partial_json": call.arguments.to_string()})));
            f.push(block_stop(index));
        }
        f.push(ev("message_delta", json!({"type": "message_delta", "delta": {"stop_reason": stop_reason(spec, &calls)?, "stop_sequence": null}, "usage": {"output_tokens": tokens(&chunks.concat())}})));
        f.push(ev("message_stop", json!({"type": "message_stop"})));
        Ok(Plan::sse(f))
    });
}
