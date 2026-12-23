//! OpenAI wire formats: Chat Completions, Responses, Embeddings and Moderations.
use base64::{engine::general_purpose::STANDARD, Engine};
use mokksy_core::plan::Plan;
use mokksy_core::registry::{Field, Registry};
use mokksy_core::spec::{check_keys, chunks_of, model_of, now, str_of, tokens, tokens_in, tool_calls_of, ToolCall};
use serde_json::{json, Value};

const MODERATION_CATEGORIES: [&str; 13] = [
    "hate",
    "hate/threatening",
    "harassment",
    "harassment/threatening",
    "illicit",
    "illicit/violent",
    "self-harm",
    "self-harm/intent",
    "self-harm/instructions",
    "sexual",
    "sexual/minors",
    "violence",
    "violence/graphic",
];

const EMBEDDINGS_FIELDS: &[(&str, Field)] = &[("embeddings", Field::Array), ("model", Field::Str)];
const MODERATION_FIELDS: &[(&str, Field)] =
    &[("flagged", Field::Bool), ("categories", Field::Array), ("model", Field::Str)];
const RESPONSES_FIELDS: &[(&str, Field)] = &[("text", Field::Str), ("toolCalls", Field::Array), ("model", Field::Str)];
const RESPONSES_STREAM_FIELDS: &[(&str, Field)] =
    &[("chunks", Field::Array), ("toolCalls", Field::Array), ("model", Field::Str)];
const CHAT_FIELDS: &[(&str, Field)] = &[
    ("text", Field::Str),
    ("toolCalls", Field::Array),
    ("finishReason", Field::Str),
    ("model", Field::Str),
    ("messageId", Field::Str),
];
const CHAT_STREAM_FIELDS: &[(&str, Field)] = &[
    ("chunks", Field::Array),
    ("toolCalls", Field::Array),
    ("finishReason", Field::Str),
    ("model", Field::Str),
    ("messageId", Field::Str),
];

fn completion_id(spec: &Value, id: u64) -> String {
    str_of(spec, "messageId").map_or_else(|| format!("chatcmpl-{id}"), String::from)
}

fn finish_reason<'a>(spec: &'a Value, calls: &[ToolCall]) -> &'a str {
    str_of(spec, "finishReason").unwrap_or(if calls.is_empty() { "stop" } else { "tool_calls" })
}

fn function_call(call: &ToolCall, arguments: String) -> Value {
    json!({"id": call.id, "type": "function", "function": {"name": call.name, "arguments": arguments}})
}

fn message_item(id: u64, status: &str, content: Value) -> Value {
    json!({"id": format!("msg_{id:x}"), "type": "message", "role": "assistant", "status": status, "content": content})
}

fn output_text(text: &str) -> Value {
    json!({"type": "output_text", "text": text, "annotations": []})
}

/// The `i`th tool call as a Responses output item; its `call_id` is what the client answers with.
fn call_item(id: u64, i: usize, call: &ToolCall, arguments: &str, status: &str) -> Value {
    json!({"id": format!("fc_{id:x}_{i}"), "type": "function_call", "call_id": call.id, "name": call.name,
        "arguments": arguments, "status": status})
}

/// The output items of a finished response: the message, if it has text, then the tool calls.
fn output_items(id: u64, text: Option<&str>, calls: &[ToolCall]) -> Vec<Value> {
    let message = text.map(|t| message_item(id, "completed", json!([output_text(t)])));
    let calls = calls.iter().enumerate().map(|(i, c)| call_item(id, i, c, &c.arguments.to_string(), "completed"));
    message.into_iter().chain(calls).collect()
}

/// A Responses API `response` object; without `done` (output items and reply text) it is the in-progress snapshot.
fn response(spec: &Value, req: &Value, id: u64, done: Option<(Vec<Value>, &str)>, created_at: u64) -> Value {
    let status = if done.is_some() { "completed" } else { "in_progress" };
    let usage = done.as_ref().map(|(_, text)| {
        let (input, output) = (tokens_in(&req["input"]) + tokens_in(&req["instructions"]), tokens(text));
        json!({"input_tokens": input, "input_tokens_details": {"cached_tokens": 0, "cache_write_tokens": 0},
            "output_tokens": output, "output_tokens_details": {"reasoning_tokens": output / 3},
            "total_tokens": input + output})
    });
    json!({
        "id": format!("resp_{id:x}"), "object": "response", "created_at": created_at, "status": status,
        "model": model_of(spec, req), "instructions": req["instructions"], "temperature": req["temperature"],
        "top_p": req.get("top_p").cloned().unwrap_or(json!(1.0)), "max_output_tokens": req["max_output_tokens"],
        "parallel_tool_calls": true, "tool_choice": "auto", "tools": [], "truncation": "disabled",
        "error": null, "incomplete_details": null, "metadata": null,
        "output": done.map_or_else(Vec::new, |(items, _)| items),
        "usage": usage
    })
}

pub fn register(r: &mut Registry) {
    r.add_checked("openai.embeddings", EMBEDDINGS_FIELDS, |spec, req, _| {
        let rows = spec.get("embeddings").and_then(Value::as_array).ok_or("openai.embeddings needs `embeddings`")?;
        // like the real API: `base64` (the SDKs' default) is little-endian f32 bytes, anything else float arrays
        let base64 = req.body["encoding_format"] == "base64";
        let data = rows
            .iter()
            .enumerate()
            .map(|(i, row)| {
                let invalid = || format!("embedding {i} must be an array of finite f32 numbers");
                let values = row.as_array().ok_or_else(invalid)?;
                let mut bytes = base64.then(|| Vec::with_capacity(values.len() * size_of::<f32>()));
                for value in values {
                    let number = value.as_f64().map(|n| n as f32).filter(|n| n.is_finite()).ok_or_else(invalid)?;
                    if let Some(bytes) = &mut bytes {
                        bytes.extend_from_slice(&number.to_le_bytes());
                    }
                }
                let embedding = bytes.map_or_else(|| row.clone(), |bytes| json!(STANDARD.encode(bytes)));
                Ok(json!({"object": "embedding", "index": i, "embedding": embedding}))
            })
            .collect::<Result<Vec<Value>, String>>()?;
        let n = rows.len();
        let body = json!({"object": "list", "data": data, "model": model_of(spec, &req.body), "usage": {"prompt_tokens": n, "total_tokens": n}});
        Ok(Plan::json(200, &body))
    });
    r.add_checked("openai.moderation", MODERATION_FIELDS, |spec, req, id| {
        let given = spec.get("categories").and_then(Value::as_array).cloned().unwrap_or_default();
        for g in &given {
            check_keys(g, &["name", "score", "inputTypes"], "a moderation category")?;
            if !str_of(g, "name").is_some_and(|n| MODERATION_CATEGORIES.contains(&n)) {
                return Err(format!("unknown moderation category in {g}"));
            }
        }
        let find = |c: &str| given.iter().find(|g| str_of(g, "name") == Some(c));
        let (mut flags, mut scores, mut types) = (json!({}), json!({}), json!({}));
        for c in MODERATION_CATEGORIES {
            let g = find(c);
            flags[c] = json!(g.is_some());
            scores[c] = g.and_then(|g| g.get("score").cloned()).unwrap_or(json!(0.0));
            types[c] = g
                .and_then(|g| g.get("inputTypes").cloned())
                .unwrap_or_else(|| json!([if c == "violence/graphic" { "image" } else { "text" }]));
        }
        let body = json!({"id": format!("modr-{id}"), "model": model_of(spec, &req.body), "results": [{
            "flagged": spec.get("flagged").and_then(Value::as_bool).unwrap_or(false),
            "categories": flags, "category_scores": scores, "category_applied_input_types": types}]});
        Ok(Plan::json(200, &body))
    });
    r.add_checked("openai.responses", RESPONSES_FIELDS, |spec, req, id| {
        let calls = tool_calls_of(spec, "call", id)?;
        let text = str_of(spec, "text");
        if text.is_none() && calls.is_empty() {
            return Err("openai.responses needs `text` or `toolCalls`".into());
        }
        let done = (output_items(id, text, &calls), text.unwrap_or_default());
        Ok(Plan::json(200, &response(spec, &req.body, id, Some(done), now())))
    });
    r.add_checked("openai.responses.stream", RESPONSES_STREAM_FIELDS, |spec, req, id| {
        let calls = tool_calls_of(spec, "call", id)?;
        // tool calls alone make a response without a message
        let chunks = if spec.get("chunks").is_none() && !calls.is_empty() { None } else { Some(chunks_of(spec)?) };
        let chunks = chunks.filter(|c| !c.is_empty() || calls.is_empty());
        let text = chunks.as_ref().map(|c| c.concat());
        let created_at = now();
        let started = response(spec, &req.body, id, None, created_at);
        let mut events = vec![
            ("response.created", json!({"response": started})),
            ("response.in_progress", json!({"response": started})),
        ];
        let mut output_index = 0;
        if let (Some(chunks), Some(text)) = (&chunks, &text) {
            let item = format!("msg_{id:x}");
            events.extend([
                (
                    "response.output_item.added",
                    json!({"output_index": 0, "item": message_item(id, "in_progress", json!([]))}),
                ),
                (
                    "response.content_part.added",
                    json!({"item_id": item, "output_index": 0, "content_index": 0, "part": output_text("")}),
                ),
            ]);
            events.extend(chunks.iter().map(|c| {
                (
                    "response.output_text.delta",
                    json!({"item_id": item, "output_index": 0, "content_index": 0, "delta": c, "logprobs": []}),
                )
            }));
            events.extend([
                (
                    "response.output_text.done",
                    json!({"item_id": item, "output_index": 0, "content_index": 0, "text": text, "logprobs": []}),
                ),
                (
                    "response.content_part.done",
                    json!({"item_id": item, "output_index": 0, "content_index": 0, "part": output_text(text)}),
                ),
                (
                    "response.output_item.done",
                    json!({"output_index": 0, "item": message_item(id, "completed", json!([output_text(text)]))}),
                ),
            ]);
            output_index = 1;
        }
        // like the real API: the item without arguments, then the arguments, then the finished item
        for (i, call) in calls.iter().enumerate() {
            let (at, item, arguments) = (output_index + i, format!("fc_{id:x}_{i}"), call.arguments.to_string());
            events.extend([
                (
                    "response.output_item.added",
                    json!({"output_index": at, "item": call_item(id, i, call, "", "in_progress")}),
                ),
                (
                    "response.function_call_arguments.delta",
                    json!({"item_id": item, "output_index": at, "delta": arguments}),
                ),
                (
                    "response.function_call_arguments.done",
                    json!({"item_id": item, "output_index": at, "name": call.name, "arguments": arguments}),
                ),
                (
                    "response.output_item.done",
                    json!({"output_index": at, "item": call_item(id, i, call, &arguments, "completed")}),
                ),
            ]);
        }
        let text = text.as_deref();
        let done = (output_items(id, text, &calls), text.unwrap_or_default());
        events.push(("response.completed", json!({"response": response(spec, &req.body, id, Some(done), created_at)})));
        let frames = events.into_iter().enumerate().map(|(i, (name, mut data))| {
            data["type"] = json!(name);
            data["sequence_number"] = json!(i);
            (Some(name.to_string()), data.to_string())
        });
        Ok(Plan::sse(frames.collect()))
    });
    r.add_checked("openai.chat", CHAT_FIELDS, |spec, req, id| {
        let calls = tool_calls_of(spec, "call", id)?;
        let text = str_of(spec, "text");
        if text.is_none() && calls.is_empty() {
            return Err("openai.chat needs `text` or `toolCalls`".into());
        }
        let words = text.map_or(0, tokens);
        let mut message = json!({"role": "assistant", "content": text, "refusal": null});
        if !calls.is_empty() {
            message["tool_calls"] = calls.iter().map(|c| function_call(c, c.arguments.to_string())).collect();
        }
        let body = json!({
            "id": completion_id(spec, id), "object": "chat.completion", "created": now(), "model": model_of(spec, &req.body),
            "choices": [{"index": 0, "message": message, "finish_reason": finish_reason(spec, &calls)}],
            "usage": {"prompt_tokens": 1, "completion_tokens": words, "total_tokens": 1 + words}
        });
        Ok(Plan::json(200, &body))
    });
    r.add_checked("openai.chat.stream", CHAT_STREAM_FIELDS, |spec, req, id| {
        let calls = tool_calls_of(spec, "call", id)?;
        let chunks = if spec.get("chunks").is_none() && !calls.is_empty() { Vec::new() } else { chunks_of(spec)? };
        let model = model_of(spec, &req.body);
        let chunk = |choices: Value, usage: Option<Value>| {
            let mut v = json!({"id": completion_id(spec, id), "object": "chat.completion.chunk", "created": now(), "model": model, "choices": choices});
            if let Some(u) = usage {
                v["usage"] = u;
            }
            (None, v.to_string())
        };
        let delta = |d: Value, fin: Value| chunk(json!([{"index": 0, "delta": d, "finish_reason": fin}]), None);
        let mut f = vec![delta(json!({"role": "assistant", "content": ""}), Value::Null)];
        f.extend(chunks.iter().map(|c| delta(json!({"content": c}), Value::Null)));
        // like the real API: first the id and name, then the arguments
        for (i, call) in calls.iter().enumerate() {
            let mut start = function_call(call, String::new());
            start["index"] = json!(i);
            f.push(delta(json!({"tool_calls": [start]}), Value::Null));
            let arguments = json!({"index": i, "function": {"arguments": call.arguments.to_string()}});
            f.push(delta(json!({"tool_calls": [arguments]}), Value::Null));
        }
        f.push(delta(json!({}), json!(finish_reason(spec, &calls))));
        if req.body.pointer("/stream_options/include_usage") == Some(&Value::Bool(true)) {
            let n = tokens(&chunks.concat());
            f.push(chunk(json!([]), Some(json!({"prompt_tokens": 1, "completion_tokens": n, "total_tokens": 1 + n}))));
        }
        f.push((None, "[DONE]".into()));
        Ok(Plan::sse(f))
    });
    r.default_value("openai.moderation", "flagged", json!(false));
}
