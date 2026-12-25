//! Scripted streams (`kind: "stream"`) and live streams (`kind: "live"`) fed through the admin API or a WebSocket.
mod common;

use common::client;
use futures_util::{SinkExt, StreamExt};
use mokksy_client::{types, Client, ClientInfo};
use serde_json::{json, Value};
use std::time::{Duration, Instant};
use tokio_tungstenite::tungstenite::Message;

async fn register(c: &Client, path: &str, respond: Value) {
    let stub: types::Stub = serde_json::from_value(json!({"path": path, "respond": respond})).unwrap();
    c.add_stub(None, None, &stub).await.unwrap();
}

async fn command(c: &Client, id: &str, body: Value) {
    c.send_stream_command(id, &serde_json::from_value(body).unwrap()).await.unwrap();
}

async fn only_stream(c: &Client) -> String {
    for _ in 0..100 {
        if let Some(s) = c.list_streams(None, None, None).await.unwrap().into_inner().pop() {
            return s.id;
        }
        tokio::time::sleep(Duration::from_millis(20)).await;
    }
    panic!("no live stream opened");
}

#[tokio::test]
async fn script_plays_chunks_delays_and_errors_in_order() {
    // [SRV-75]
    let c = client().await;
    register(
        &c,
        "/s",
        json!({"kind": "stream", "steps": [
            {"action": "chunk", "data": "a"},
            {"action": "chunk", "data": {"x": 1}, "event": "m", "delayMs": 80},
            {"action": "error", "data": "boom"}
        ]}),
    )
    .await;

    let start = Instant::now();
    let body = reqwest::get(format!("{}/s", c.baseurl())).await.unwrap().text().await.unwrap();

    assert_eq!(body, "data: a\n\nevent: m\ndata: {\"x\":1}\n\nevent: error\ndata: boom\n\n");
    assert!(start.elapsed() >= Duration::from_millis(80), "per-step delay is honoured");
}

#[tokio::test]
async fn script_supports_ndjson_framing() {
    // [SRV-76]
    let c = client().await;
    register(
        &c,
        "/n",
        json!({"kind": "stream", "framing": "ndjson", "steps": [{"action": "chunk", "data": {"n": 1}}, {"action": "chunk", "data": {"n": 2}}]}),
    )
    .await;

    let body = reqwest::get(format!("{}/n", c.baseurl())).await.unwrap().text().await.unwrap();

    assert_eq!(body, "{\"n\":1}\n{\"n\":2}\n");
}

#[tokio::test]
async fn script_abort_breaks_the_connection_mid_body() {
    // [SRV-75]
    let c = client().await;
    register(&c, "/x", json!({"kind": "stream", "steps": [{"action": "chunk", "data": "a"}, {"action": "abort"}, {"action": "chunk", "data": "never"}]})).await;

    let mut response = reqwest::get(format!("{}/x", c.baseurl())).await.unwrap();
    let mut seen = String::new();
    let outcome = loop {
        match response.chunk().await {
            Ok(Some(chunk)) => seen.push_str(&String::from_utf8_lossy(&chunk)),
            other => break other,
        }
    };

    assert!(outcome.is_err(), "an abort is a transport error, not a clean end");
    assert!(!seen.contains("never"));
}

#[tokio::test]
async fn invalid_script_is_rejected_at_registration() {
    let c = client().await;
    let stub: types::Stub =
        serde_json::from_value(json!({"path": "/bad", "respond": {"kind": "stream", "steps": [{"oops": 1}]}})).unwrap();

    assert_eq!(c.add_stub(None, None, &stub).await.unwrap_err().status().unwrap(), 400);
}

#[tokio::test]
async fn live_stream_forwards_commands_to_the_open_connection() {
    // [SRV-110, SRV-112, SRV-113]
    let c = client().await;
    register(&c, "/live", json!({"kind": "live"})).await;
    let mut response = reqwest::get(format!("{}/live", c.baseurl())).await.unwrap();
    let id = only_stream(&c).await;
    assert_eq!(response.headers()["x-mokksy-stream-id"], id.as_str());

    command(&c, &id, json!({"action": "chunk", "data": "hello"})).await;
    assert_eq!(response.chunk().await.unwrap().unwrap(), "data: hello\n\n");

    command(&c, &id, json!({"action": "error", "data": {"code": 7}})).await;
    assert_eq!(response.chunk().await.unwrap().unwrap(), "event: error\ndata: {\"code\":7}\n\n");

    command(&c, &id, json!({"action": "close"})).await;
    assert!(response.chunk().await.unwrap().is_none(), "close ends the body cleanly");
    assert_eq!(
        c.send_stream_command(&id, &serde_json::from_value(json!({"action": "close"})).unwrap())
            .await
            .unwrap_err()
            .status()
            .unwrap(),
        404
    );
    assert!(c.list_streams(None, None, None).await.unwrap().into_inner().is_empty());
}

#[tokio::test]
async fn live_chunk_sends_json_null_as_null_like_a_script_step() {
    // [SRV-112]
    let c = client().await;
    register(&c, "/live", json!({"kind": "live", "framing": "ndjson"})).await;
    let mut response = reqwest::get(format!("{}/live", c.baseurl())).await.unwrap();
    let id = only_stream(&c).await;
    let send = |body: Value| {
        reqwest::Client::new().post(format!("{}/__mokksy/streams/{id}/commands", c.baseurl())).json(&body).send()
    };

    assert_eq!(send(json!({"action": "chunk", "data": null})).await.unwrap().status(), 204);
    assert_eq!(response.chunk().await.unwrap().unwrap(), "null\n");

    assert_eq!(send(json!({"action": "chunk"})).await.unwrap().status(), 204);
    assert_eq!(response.chunk().await.unwrap().unwrap(), "\n", "an absent `data` is an empty frame");
}

#[tokio::test]
async fn live_stream_abort_drops_the_connection() {
    // [SRV-112]
    let c = client().await;
    register(&c, "/live", json!({"kind": "live"})).await;
    let mut response = reqwest::get(format!("{}/live", c.baseurl())).await.unwrap();
    let id = only_stream(&c).await;

    command(&c, &id, json!({"action": "abort"})).await;

    assert!(response.chunk().await.is_err());
}

#[tokio::test]
async fn websocket_commands_reach_the_open_connection() {
    // [SRV-114]
    let c = client().await;
    register(&c, "/live", json!({"kind": "live", "framing": "ndjson"})).await;
    let mut response = reqwest::get(format!("{}/live", c.baseurl())).await.unwrap();
    let id = only_stream(&c).await;

    let ws_url = format!("{}/__mokksy/streams/{id}/ws", c.baseurl().replacen("http", "ws", 1));
    let (mut ws, _) = tokio_tungstenite::connect_async(ws_url).await.unwrap();
    ws.send(Message::text(r#"{"action":"chunk","data":{"n":1}}"#)).await.unwrap();

    assert_eq!(response.chunk().await.unwrap().unwrap(), "{\"n\":1}\n");
}

#[tokio::test]
async fn websocket_rejects_an_event_with_a_line_break() {
    // [SRV-114, SRV-112]
    let c = client().await;
    register(&c, "/live-ws-event", json!({"kind": "live"})).await;
    let mut response = reqwest::get(format!("{}/live-ws-event", c.baseurl())).await.unwrap();
    let id = only_stream(&c).await;

    let ws_url = format!("{}/__mokksy/streams/{id}/ws", c.baseurl().replacen("http", "ws", 1));
    let (mut ws, _) = tokio_tungstenite::connect_async(ws_url).await.unwrap();
    ws.send(Message::text(r#"{"action":"chunk","event":"a\nevent: forged","data":"x"}"#)).await.unwrap();
    let reply = ws.next().await.unwrap().unwrap();
    assert_eq!(reply.to_text().unwrap(), r#"{"error":"command rejected"}"#);

    ws.send(Message::text(r#"{"action":"chunk","data":"ok"}"#)).await.unwrap();
    assert_eq!(response.chunk().await.unwrap().unwrap(), "data: ok\n\n", "the forged frame never reached the body");
}

#[tokio::test]
async fn chunk_delay_separates_the_chunks_of_a_script_but_not_live_commands() {
    // [SRV-71]
    let c = client().await;
    let gap = Duration::from_millis(400);
    let frames = json!([{"data": "1"}, {"data": "2"}, {"data": "3"}]);
    register(&c, "/s", json!({"kind": "sse", "frames": frames, "chunkDelayMs": 400})).await;
    register(&c, "/live", json!({"kind": "live", "chunkDelayMs": 5000})).await;

    let mut response = reqwest::get(format!("{}/s", c.baseurl())).await.unwrap();
    response.chunk().await.unwrap().unwrap();
    let first = Instant::now();
    while response.chunk().await.unwrap().is_some() {}
    assert!(first.elapsed() >= gap * 2, "one delay between each pair of chunks");

    let mut live = reqwest::get(format!("{}/live", c.baseurl())).await.unwrap();
    let id = only_stream(&c).await;
    let start = Instant::now();
    command(&c, &id, json!({"action": "chunk", "data": "a"})).await;
    command(&c, &id, json!({"action": "chunk", "data": "b"})).await;
    let mut seen = String::new();
    while !seen.contains("data: b") {
        seen.push_str(&String::from_utf8_lossy(&live.chunk().await.unwrap().unwrap()));
    }
    assert!(start.elapsed() < Duration::from_secs(2), "live chunks ignore the 5 s chunkDelayMs");
}

#[tokio::test]
async fn sse_frames_split_multi_line_data_into_data_lines() {
    // [SRV-74]
    let c = client().await;
    let frames = json!([{"data": "one"}, {"event": "e", "data": "a\nb\r\nc"}, {"data": {"k": 1}}]);
    register(&c, "/s", json!({"kind": "sse", "frames": frames})).await;

    let body = reqwest::get(format!("{}/s", c.baseurl())).await.unwrap().text().await.unwrap();

    assert_eq!(body, "data: one\n\nevent: e\ndata: a\ndata: b\ndata: c\n\ndata: {\"k\":1}\n\n");
}

#[tokio::test]
async fn streamed_replies_answer_with_the_given_status() {
    // [SRV-110, SRV-131]
    let c = client().await;
    register(
        &c,
        "/limited",
        json!({"kind": "stream", "status": 429, "steps": [{"action": "error", "data": "slow down"}]}),
    )
    .await;
    register(&c, "/down", json!({"kind": "sse", "status": 503, "frames": [{"data": "x"}]})).await;
    register(
        &c,
        "/created",
        json!({
            "kind": "live", "status": 201, "headers": {"x-mokksy-stream-id": "fixed"}
        }),
    )
    .await;

    let limited = reqwest::get(format!("{}/limited", c.baseurl())).await.unwrap();
    assert_eq!(limited.status(), 429);
    assert_eq!(limited.headers()["content-type"], "text/event-stream");
    assert_eq!(limited.text().await.unwrap(), "event: error\ndata: slow down\n\n");
    assert_eq!(reqwest::get(format!("{}/down", c.baseurl())).await.unwrap().status(), 503);

    let mut created = reqwest::get(format!("{}/created", c.baseurl())).await.unwrap();
    assert_eq!(created.status(), 201);
    let id = created.headers()["x-mokksy-stream-id"].to_str().unwrap();
    command(&c, id, json!({"action": "close"})).await;
    assert!(created.chunk().await.unwrap().is_none());
}

#[tokio::test]
async fn invalid_stream_status_is_rejected_at_registration() {
    // [SRV-131]
    let c = client().await;
    for status in [-1, 99, 101, 1000, 70000] {
        let stub: types::Stub = serde_json::from_value(
            json!({"path": "/bad", "respond": {"kind": "stream", "status": status, "steps": []}}),
        )
        .unwrap();
        assert_eq!(c.add_stub(None, None, &stub).await.unwrap_err().status().unwrap(), 400, "status {status}");
    }
}

#[tokio::test]
async fn reset_ends_the_open_live_streams() {
    // [SRV-115]
    let c = client().await;
    register(&c, "/live-reset", json!({"kind": "live"})).await;
    let response = reqwest::get(format!("{}/live-reset", c.baseurl())).await.unwrap();
    only_stream(&c).await;

    c.reset(None, None).await.unwrap();

    let body = tokio::time::timeout(Duration::from_secs(5), response.text()).await.expect("body ends after reset");
    assert_eq!(body.unwrap(), "");
    assert!(c.list_streams(None, None, None).await.unwrap().into_inner().is_empty());
}

#[tokio::test]
async fn reset_of_another_scope_keeps_live_streams_open() {
    // [SRV-115]
    let c = client().await;
    let stub: types::Stub =
        serde_json::from_value(json!({"path": "/live-scoped", "respond": {"kind": "live"}})).unwrap();
    c.add_stub(Some("A"), None, &stub).await.unwrap();
    let mut response = reqwest::get(format!("{}/__scope/A/live-scoped", c.baseurl())).await.unwrap();
    let id = only_stream(&c).await;

    c.reset(Some("B"), None).await.unwrap();
    assert_eq!(c.list_streams(None, None, None).await.unwrap().into_inner().len(), 1);
    command(&c, &id, json!({"action": "chunk", "data": "still here"})).await;
    assert_eq!(response.chunk().await.unwrap().unwrap(), "data: still here\n\n");

    c.clear_stubs(Some("A"), None).await.unwrap();
    let end = tokio::time::timeout(Duration::from_secs(5), response.chunk()).await.expect("stream still open");
    assert!(end.unwrap().is_none(), "clearing the stubs of the scope ends its streams");
}

#[tokio::test]
async fn removing_a_live_stub_ends_its_streams() {
    // [SRV-115]
    let c = client().await;
    let stub: types::Stub = serde_json::from_value(json!({"path": "/live-rm", "respond": {"kind": "live"}})).unwrap();
    let id = c.add_stub(None, None, &stub).await.unwrap().into_inner().id;
    let response = reqwest::get(format!("{}/live-rm", c.baseurl())).await.unwrap();
    only_stream(&c).await;

    c.remove_stub(&id, None, None).await.unwrap();

    let body = tokio::time::timeout(Duration::from_secs(5), response.text()).await.expect("body ends after removal");
    assert_eq!(body.unwrap(), "");
}

#[tokio::test]
async fn streams_over_cleartext_http2() {
    // [SRV-137, SRV-74]
    let c = client().await;
    register(&c, "/h2", json!({"kind": "sse", "frames": [{"data": "a"}]})).await;
    let h2 = reqwest::Client::builder().http2_prior_knowledge().build().unwrap();

    let response = h2.get(format!("{}/h2", c.baseurl())).send().await.unwrap();

    assert_eq!(response.version(), reqwest::Version::HTTP_2);
    assert_eq!(response.text().await.unwrap(), "data: a\n\n");
}
