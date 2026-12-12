//! OpenAI Chat Completions wire format.
use base64::{engine::general_purpose::STANDARD, Engine};
use mokksy_core::plan::Plan;
use mokksy_core::registry::{Field, Registry};
use mokksy_core::spec::{check_keys, chunks_of, model_of, now, str_of, tool_calls_of, ToolCall};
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

/// Rough token estimate: whitespace-separated words across every string leaf.
fn words_in(v: &Value) -> usize {
    match v {
        Value::String(s) => s.split_whitespace().count(),
        Value::Array(a) => a.iter().map(words_in).sum(),
        Value::Object(o) => o.values().map(words_in).sum(),
        _ => 0,
    }
}

const EMBEDDINGS_FIELDS: &[(&str, Field)] = &[("embeddings", Field::Array), ("model", Field::Str)];
const MODERATION_FIELDS: &[(&str, Field)] =
    &[("flagged", Field::Bool), ("categories", Field::Array), ("model", Field::Str)];
const RESPONSES_FIELDS: &[(&str, Field)] = &[("text", Field::Str), ("model", Field::Str)];
const RESPONSES_STREAM_FIELDS: &[(&str, Field)] = &[("chunks", Field::Array), ("model", Field::Str)];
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

/// A Responses API `response` object; `completed: false` gives the in-progress snapshot (empty output, null usage).
fn response(spec: &Value, req: &Value, id: u64, text: &str, completed: bool, created_at: u64) -> Value {
    let (input, output) = (words_in(&req["input"]) + words_in(&req["instructions"]), text.split_whitespace().count());
    let content = json!([{"type": "output_text", "text": text, "annotations": []}]);
    let items = json!([{"id": format!("msg_{id:x}"), "type": "message", "role": "assistant", "status": "completed", "content": content}]);
    json!({
        "id": format!("resp_{id:x}"), "object": "response", "created_at": created_at,
        "status": if completed { "completed" } else { "in_progress" },
        "model": model_of(spec, req), "instructions": req["instructions"], "temperature": req["temperature"],
        "top_p": req.get("top_p").cloned().unwrap_or(json!(1.0)), "max_output_tokens": req["max_output_tokens"],
        "parallel_tool_calls": true, "tool_choice": "auto", "tools": [], "truncation": "disabled",
        "error": null, "incomplete_details": null, "metadata": null,
        "output": if completed { items } else { json!([]) },
        "usage": if completed { json!({"input_tokens": input, "input_tokens_details": {"cached_tokens": 0, "cache_write_tokens": 0},
                      "output_tokens": output, "output_tokens_details": {"reasoning_tokens": output / 3},
                      "total_tokens": input + output}) } else { Value::Null }
    })
}

pub fn register(r: &mut Registry) {
    r.add_checked("openai.embeddings", EMBEDDINGS_FIELDS, |spec, req, _| {
        let rows = spec.get("embeddings").and_then(Value::as_array).ok_or("openai.embeddings needs `embeddings`")?;
        // like the real API: `base64` (the SDKs' default) is little-endian f32 bytes, anything else float arrays
        let base64 = req["encoding_format"] == "base64";
        let encode = |e: &Value| -> Result<Value, String> {
            if !base64 {
                return Ok(e.clone());
            }
            let floats = e.as_array().ok_or("an embedding must be an array of numbers")?;
            let bytes: Option<Vec<u8>> = floats.iter().map(|f| f.as_f64().map(|f| (f as f32).to_le_bytes())).collect::<Option<Vec<_>>>().map(|v| v.concat());
            Ok(json!(STANDARD.encode(bytes.ok_or("an embedding must be an array of numbers")?)))
        };
        let data = rows.iter().enumerate().map(|(i, e)| Ok(json!({"object": "embedding", "index": i, "embedding": encode(e)?}))).collect::<Result<Vec<Value>, String>>()?;
        let n = rows.len();
        let body = json!({"object": "list", "data": data, "model": model_of(spec, req), "usage": {"prompt_tokens": n, "total_tokens": n}});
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
        let body = json!({"id": format!("modr-{id}"), "model": model_of(spec, req), "results": [{
            "flagged": spec.get("flagged").and_then(Value::as_bool).unwrap_or(false),
            "categories": flags, "category_scores": scores, "category_applied_input_types": types}]});
        Ok(Plan::json(200, &body))
    });
    r.add_checked("openai.responses", RESPONSES_FIELDS, |spec, req, id| {
        let text = str_of(spec, "text").ok_or("openai.responses needs `text`")?;
        Ok(Plan::json(200, &response(spec, req, id, text, true, now())))
    });
    r.add_checked("openai.responses.stream", RESPONSES_STREAM_FIELDS, |spec, req, id| {
        let chunks = chunks_of(spec)?;
        let text = chunks.concat();
        let (item, part) = (format!("msg_{id:x}"), json!({"type": "output_text", "text": "", "annotations": []}));
        let message = |status: &str, content: Value| json!({"id": item, "type": "message", "role": "assistant", "status": status, "content": content});
        let created_at = now();
        let started = |text: &str, done: bool| response(spec, req, id, text, done, created_at);
        let mut events = vec![
            ("response.created", json!({"response": started("", false)})),
            ("response.in_progress", json!({"response": started("", false)})),
            ("response.output_item.added", json!({"output_index": 0, "item": message("in_progress", json!([]))})),
            ("response.content_part.added", json!({"item_id": item, "output_index": 0, "content_index": 0, "part": part})),
        ];
        events.extend(chunks.iter().map(|c| {
            ("response.output_text.delta", json!({"item_id": item, "output_index": 0, "content_index": 0, "delta": c, "logprobs": []}))
        }));
        let done = json!({"type": "output_text", "text": text, "annotations": []});
        events.extend([
            ("response.output_text.done", json!({"item_id": item, "output_index": 0, "content_index": 0, "text": text, "logprobs": []})),
            ("response.content_part.done", json!({"item_id": item, "output_index": 0, "content_index": 0, "part": done})),
            ("response.output_item.done", json!({"output_index": 0, "item": message("completed", json!([done]))})),
            ("response.completed", json!({"response": started(&text, true)})),
        ]);
        let frames = events.into_iter().enumerate().map(|(i, (name, mut data))| {
            data["type"] = json!(name);
            data["sequence_number"] = json!(i);
            (Some(name.to_string()), data.to_string())
        });
        Ok(Plan::Sse(frames.collect()))
    });
    r.add_checked("openai.chat", CHAT_FIELDS, |spec, req, id| {
        let calls = tool_calls_of(spec, "call", id)?;
        let text = str_of(spec, "text");
        if text.is_none() && calls.is_empty() {
            return Err("openai.chat needs `text` or `toolCalls`".into());
        }
        let words = text.map_or(0, |t| t.split_whitespace().count());
        let mut message = json!({"role": "assistant", "content": text, "refusal": null});
        if !calls.is_empty() {
            message["tool_calls"] = calls.iter().map(|c| function_call(c, c.arguments.to_string())).collect();
        }
        let body = json!({
            "id": completion_id(spec, id), "object": "chat.completion", "created": now(), "model": model_of(spec, req),
            "choices": [{"index": 0, "message": message, "finish_reason": finish_reason(spec, &calls)}],
            "usage": {"prompt_tokens": 1, "completion_tokens": words, "total_tokens": 1 + words}
        });
        Ok(Plan::json(200, &body))
    });
    r.add_checked("openai.chat.stream", CHAT_STREAM_FIELDS, |spec, req, id| {
        let calls = tool_calls_of(spec, "call", id)?;
        let chunks = if spec.get("chunks").is_none() && !calls.is_empty() { Vec::new() } else { chunks_of(spec)? };
        let model = model_of(spec, req);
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
        if req.pointer("/stream_options/include_usage") == Some(&Value::Bool(true)) {
            let n = chunks.len();
            f.push(chunk(json!([]), Some(json!({"prompt_tokens": 1, "completion_tokens": n, "total_tokens": 1 + n}))));
        }
        f.push((None, "[DONE]".into()));
        Ok(Plan::Sse(f))
    });
}
