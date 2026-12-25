//! A stub that would silently answer something else than intended is rejected at registration.
mod common;

use common::serve;
use serde_json::{json, Value};

async fn post(url: String, body: &Value) -> (u16, String) {
    let r = reqwest::Client::new().post(url).json(body).send().await.unwrap();
    (r.status().as_u16(), r.text().await.unwrap())
}

#[tokio::test]
async fn bad_respond_fields_are_rejected_with_a_reason() {
    // [SRV-26]
    let base = serve(mokksy::app()).await;
    let call = |c: Value| json!({"kind": "openai.chat", "toolCalls": [c]});
    for (respond, reason) in [
        (json!({"kind": "raw", "status": "429"}), "`status` must be an integer"),
        (json!({"kind": "openai.chat", "text": "x", "status": 429}), "unknown field `status`"),
        (json!({"kind": "openai.chat", "text": "x", "finish_reason": "length"}), "unknown field `finish_reason`"),
        (json!({"kind": "openai.chat", "text": "x", "finishReason": 5}), "`finishReason` must be a string"),
        (json!({"kind": "openai.chat"}), "needs `text` or `toolCalls`"),
        (json!({"kind": "sse", "frames": ["a"]}), "an sse frame must be an object"),
        (json!({"kind": "sse", "frames": [{"dta": "a"}]}), "unknown field `dta`"),
        (json!({"kind": "stream", "steps": [{"action": "chunk", "data": "a", "delayMs": "5"}]}), "`delayMs` must be"),
        // [SRV-83]
        (json!({"kind": "openai.moderation", "categories": [{"name": "violense"}]}), "unknown moderation category"),
        (call(json!({"arguments": {}})), "needs a `name`"),
        (call(json!({"name": "f", "arguments": "{}"})), "must be a JSON object"),
        (call(json!({"name": "f", "args": {}})), "unknown field `args`"),
        // [SRV-86]
        (json!({"kind": "ollama.embed", "embeddings": [["a"]]}), "must be an array of numbers"),
        // [SRV-29]
        (json!({"kind": "sse", "frames": [{"event": "a\nb", "data": "x"}]}), "`event` must not contain a line break"),
        (
            json!({"kind": "stream", "steps": [{"action": "chunk", "data": "x", "event": "a\rb"}]}),
            "`event` must not contain a line break",
        ),
        (
            json!({"kind": "stream", "steps": [{"action": "chunk", "data": "x", "event": 5}]}),
            "`event` must be a string",
        ),
    ] {
        let (status, body) = post(format!("{base}/__mokksy/stubs"), &json!({"path": "/x", "respond": respond})).await;
        assert_eq!(status, 400, "{respond} -> {body}");
        assert!(body.contains(reason), "{respond} -> {body}");
    }
}

#[tokio::test]
async fn a_tool_call_id_must_be_a_string_for_every_provider() {
    // [SRV-85]
    let base = serve(mokksy::app()).await;
    for kind in ["openai.chat", "openai.responses", "anthropic.messages", "gemini.generate", "ollama.chat"] {
        for (id, expected) in [(json!(7), 400), (json!(null), 201), (json!("c"), 201)] {
            let respond = json!({"kind": kind, "toolCalls": [{"name": "f", "id": id}]});
            let (status, body) =
                post(format!("{base}/__mokksy/stubs"), &json!({"path": "/x", "respond": respond})).await;
            assert_eq!(status, expected, "{respond} -> {body}");
            assert!(expected != 400 || body.contains("tool call `id` must be a string"), "{respond} -> {body}");
        }
    }
}

#[tokio::test]
async fn a_bad_stream_command_is_a_400() {
    let base = serve(mokksy::app()).await;
    let (status, body) = post(format!("{base}/__mokksy/streams/s/commands"), &json!({"action": "zzz"})).await;
    assert_eq!(status, 400, "{body}");
}

#[tokio::test]
async fn a_stream_command_event_with_a_line_break_is_a_400() {
    // [SRV-112]
    let base = serve(mokksy::app()).await;
    let command = json!({"action": "chunk", "event": "a\nevent: forged", "data": "x"});
    let (status, body) = post(format!("{base}/__mokksy/streams/s/commands"), &command).await;
    assert_eq!(status, 400, "{body}");
    assert!(body.contains("line break"), "{body}");
}

#[tokio::test]
async fn a_mistyped_admin_url_is_not_journaled() {
    // [SRV-99]
    let base = serve(mokksy::app()).await;
    let r = reqwest::get(format!("{base}/__mokksy/request")).await.unwrap();
    assert_eq!(r.status(), 404);
    assert!(r.text().await.unwrap().contains("unknown admin endpoint"));
    let unmatched = reqwest::get(format!("{base}/__mokksy/unmatched")).await.unwrap().text().await.unwrap();
    assert_eq!(unmatched, "[]");
}
