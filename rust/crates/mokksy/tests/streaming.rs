//! Scripted streams (`kind: "stream"`) and live streams (`kind: "live"`) fed through the admin API or a WebSocket.
use futures_util::SinkExt;
use mokksy_client::{types, Client, ClientInfo};
use serde_json::{json, Value};
use std::time::{Duration, Instant};
use tokio_tungstenite::tungstenite::Message;

async fn client() -> Client {
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let url = format!("http://{}", listener.local_addr().unwrap());
    tokio::spawn(async move { axum::serve(listener, mokksy::app()).await.unwrap() });
    Client::new(&url)
}

async fn register(c: &Client, path: &str, respond: Value) {
    let stub: types::Stub = serde_json::from_value(json!({"path": path, "respond": respond})).unwrap();
    c.add_stub(None, &stub).await.unwrap();
}

async fn command(c: &Client, id: &str, body: Value) {
    c.send_stream_command(id, &serde_json::from_value(body).unwrap()).await.unwrap();
}

async fn only_stream(c: &Client) -> String {
    for _ in 0..100 {
        if let Some(s) = c.list_streams(None, None).await.unwrap().into_inner().pop() {
            return s.id;
        }
        tokio::time::sleep(Duration::from_millis(20)).await;
    }
    panic!("no live stream opened");
}

#[tokio::test]
async fn script_plays_chunks_delays_and_errors_in_order() {
    let c = client().await;
    register(
        &c,
        "/s",
        json!({"kind": "stream", "steps": [
            {"chunk": "a"},
            {"chunk": {"x": 1}, "event": "m", "delayMs": 80},
            {"error": "boom"}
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
        json!({"kind": "stream", "framing": "ndjson", "steps": [{"chunk": {"n": 1}}, {"chunk": {"n": 2}}]}),
    )
    .await;

    let body = reqwest::get(format!("{}/n", c.baseurl())).await.unwrap().text().await.unwrap();

    assert_eq!(body, "{\"n\":1}\n{\"n\":2}\n");
}

#[tokio::test]
async fn script_abort_breaks_the_connection_mid_body() {
    // [SRV-75]
    let c = client().await;
    register(&c, "/x", json!({"kind": "stream", "steps": [{"chunk": "a"}, {"abort": true}, {"chunk": "never"}]})).await;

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

    assert_eq!(c.add_stub(None, &stub).await.unwrap_err().status().unwrap(), 400);
}

#[tokio::test]
async fn live_stream_forwards_commands_to_the_open_connection() {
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
    assert!(c.list_streams(None, None).await.unwrap().into_inner().is_empty());
}

#[tokio::test]
async fn live_stream_abort_drops_the_connection() {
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
async fn unknown_stream_command_is_a_404() {
    // [SRV-113]
    let c = client().await;

    let err =
        c.send_stream_command("nope", &serde_json::from_value(json!({"action": "close"})).unwrap()).await.unwrap_err();

    assert_eq!(err.status().unwrap(), 404);
}
