//! A stub that would silently answer something else than intended is rejected at registration.
use serde_json::{json, Value};

async fn serve() -> String {
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let url = format!("http://{}", listener.local_addr().unwrap());
    tokio::spawn(async move { axum::serve(listener, mokksy::app()).await.unwrap() });
    url
}

async fn post(url: String, body: &Value) -> (u16, String) {
    let r = reqwest::Client::new().post(url).json(body).send().await.unwrap();
    (r.status().as_u16(), r.text().await.unwrap())
}

#[tokio::test]
async fn bad_respond_fields_are_rejected_with_a_reason() {
    let base = serve().await;
    let call = |c: Value| json!({"kind": "openai.chat", "toolCalls": [c]});
    for (respond, reason) in [
        (json!({"kind": "raw", "status": "429"}), "`status` must be an integer"),
        (json!({"kind": "openai.chat", "text": "x", "status": 429}), "unknown field `status`"),
        (json!({"kind": "openai.chat", "text": "x", "finish_reason": "length"}), "unknown field `finish_reason`"),
        (json!({"kind": "openai.chat", "text": "x", "finishReason": 5}), "`finishReason` must be a string"),
        (json!({"kind": "openai.chat"}), "needs `text` or `toolCalls`"),
        (json!({"kind": "sse", "frames": ["a"]}), "an sse frame must be an object"),
        (json!({"kind": "sse", "frames": [{"dta": "a"}]}), "unknown field `dta`"),
        (json!({"kind": "stream", "steps": [{"chunk": "a", "delayMs": "5"}]}), "`delayMs` must be"),
        (json!({"kind": "openai.moderation", "categories": [{"name": "violense"}]}), "unknown moderation category"),
        (call(json!({"arguments": {}})), "needs a `name`"),
        (call(json!({"name": "f", "arguments": "{}"})), "must be a JSON object"),
        (call(json!({"name": "f", "args": {}})), "unknown field `args`"),
    ] {
        let (status, body) = post(format!("{base}/__mokksy/stubs"), &json!({"path": "/x", "respond": respond})).await;
        assert_eq!(status, 400, "{respond} -> {body}");
        assert!(body.contains(reason), "{respond} -> {body}");
    }
}

#[tokio::test]
async fn a_bad_stream_command_is_a_400() {
    let base = serve().await;
    let (status, body) = post(format!("{base}/__mokksy/streams/s/commands"), &json!({"action": "zzz"})).await;
    assert_eq!(status, 400, "{body}");
}

#[tokio::test]
async fn a_mistyped_admin_url_is_not_journaled() {
    let base = serve().await;
    let r = reqwest::get(format!("{base}/__mokksy/request")).await.unwrap();
    assert_eq!(r.status(), 404);
    assert!(r.text().await.unwrap().contains("unknown admin endpoint"));
    let unmatched = reqwest::get(format!("{base}/__mokksy/unmatched")).await.unwrap().text().await.unwrap();
    assert_eq!(unmatched, "[]");
}
