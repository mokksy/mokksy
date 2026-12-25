//! Byte payloads: base64 fields on stream steps, live commands and `raw` replies, framed without decoding.
mod common;

use base64::Engine;
use common::serve;
use futures_util::{SinkExt, StreamExt};
use serde_json::{json, Value};
use std::time::Duration;
use tokio_tungstenite::tungstenite::Message;

fn b64(bytes: &[u8]) -> String {
    base64::engine::general_purpose::STANDARD.encode(bytes)
}

async fn post(url: String, body: &Value) -> (u16, String) {
    let r = reqwest::Client::new().post(url).json(body).send().await.unwrap();
    (r.status().as_u16(), r.text().await.unwrap())
}

async fn register(base: &str, path: &str, respond: Value) {
    let (status, body) = post(format!("{base}/__mokksy/stubs"), &json!({"path": path, "respond": respond})).await;
    assert_eq!(status, 201, "{body}");
}

async fn get_bytes(url: String) -> (reqwest::header::HeaderMap, Vec<u8>) {
    let r = reqwest::get(url).await.unwrap();
    (r.headers().clone(), r.bytes().await.unwrap().to_vec())
}

/// Opens `path` (a live stub) and returns the response and its stream id.
async fn open(base: &str, path: &str) -> (reqwest::Response, String) {
    let response = reqwest::get(format!("{base}{path}")).await.unwrap();
    let id = response.headers()["x-mokksy-stream-id"].to_str().unwrap().to_string();
    (response, id)
}

async fn send(base: &str, id: &str, command: Value) -> (u16, String) {
    post(format!("{base}/__mokksy/streams/{id}/commands"), &command).await
}

/// Reads the body until it holds `len` bytes.
async fn read(response: &mut reqwest::Response, len: usize) -> Vec<u8> {
    let mut seen = Vec::new();
    while seen.len() < len {
        let chunk = tokio::time::timeout(Duration::from_secs(5), response.chunk()).await.unwrap().unwrap().unwrap();
        seen.extend_from_slice(&chunk);
    }
    seen
}

const MALFORMED: &[u8] = &[0xff, 0xfe, b'\n', 0x00, b'\r', b'\r', b'\n', b'z'];
const MALFORMED_SSE: &[u8] = b"data: \xff\xfe\ndata: \x00\ndata: \ndata: z\n\n";

#[tokio::test]
async fn steps_and_commands_share_one_shape_and_reject_the_same_mistakes() {
    // [SRV-146, SRV-147]
    let base = serve(mokksy::app()).await;
    for (item, reason) in [
        (json!({"chunk": "a"}), "unknown field `chunk`"),
        (json!({"data": "a"}), "needs `action`"),
        (json!({"action": "zzz"}), "unknown action `zzz`"),
        (
            json!({"action": "chunk", "data": "a", "dataBase64": "YQ=="}),
            "`data` and `dataBase64` are mutually exclusive",
        ),
        (json!({"action": "chunk", "dataBase64": "not base64!"}), "invalid `dataBase64`"),
        (json!({"action": "chunk", "dataBase64": 5}), "`dataBase64` must be a string"),
        (json!({"action": "abort", "data": "x"}), "`abort` takes no `data`"),
        (json!({"action": "abort", "event": "e"}), "`abort` takes no `event`"),
    ] {
        let stream = json!({"path": "/x", "respond": {"kind": "stream", "steps": [item]}});
        let (status, body) = post(format!("{base}/__mokksy/stubs"), &stream).await;
        assert!(status == 400 && body.contains(reason), "step {item} -> {status} {body}");
        let (status, body) = send(&base, "nope", item.clone()).await;
        assert!(status == 400 && body.contains(reason), "command {item} -> {status} {body}");
    }

    let close = json!({"path": "/x", "respond": {"kind": "stream", "steps": [{"action": "close"}]}});
    let (status, body) = post(format!("{base}/__mokksy/stubs"), &close).await;
    assert!(status == 400 && body.contains("`close` is a live command"), "{body}");
    for (command, reason) in [
        (json!({"action": "chunk", "delayMs": 5}), "unknown field `delayMs`"),
        (json!({"action": "close", "data": "x"}), "`close` takes no `data`"),
    ] {
        let (status, body) = send(&base, "nope", command.clone()).await;
        assert!(status == 400 && body.contains(reason), "command {command} -> {status} {body}");
    }
}

#[tokio::test]
async fn every_byte_value_round_trips_under_raw_and_ndjson() {
    // [SRV-147, SRV-148]
    let base = serve(mokksy::app()).await;
    let all: Vec<u8> = (0..=255).collect();
    for (framing, expected) in [("raw", all.clone()), ("ndjson", [&all[..], b"\n"].concat())] {
        let step = json!({"action": "chunk", "dataBase64": b64(&all)});
        register(&base, &format!("/s/{framing}"), json!({"kind": "stream", "framing": framing, "steps": [step]})).await;
        assert_eq!(get_bytes(format!("{base}/s/{framing}")).await.1, expected, "script {framing}");

        register(&base, &format!("/l/{framing}"), json!({"kind": "live", "framing": framing})).await;
        let (mut response, id) = open(&base, &format!("/l/{framing}")).await;
        assert_eq!(send(&base, &id, step).await.0, 204);
        assert_eq!(read(&mut response, expected.len()).await, expected, "live {framing}");
    }
}

#[tokio::test]
async fn sse_frames_invalid_utf8_and_nul_bytes_without_decoding_them() {
    // [SRV-148, SRV-74]
    let base = serve(mokksy::app()).await;
    let chunk = json!({"action": "chunk", "dataBase64": b64(MALFORMED)});
    let error = json!({"action": "error", "dataBase64": b64(b"\xc3")});
    let error_frame: &[u8] = b"event: error\ndata: \xc3\n\n";
    register(&base, "/script", json!({"kind": "stream", "steps": [chunk, error]})).await;
    assert_eq!(get_bytes(format!("{base}/script")).await.1, [MALFORMED_SSE, error_frame].concat());

    register(&base, "/live", json!({"kind": "live"})).await;
    let (mut response, id) = open(&base, "/live").await;
    assert_eq!(send(&base, &id, chunk.clone()).await.0, 204);
    assert_eq!(read(&mut response, MALFORMED_SSE.len()).await, MALFORMED_SSE, "HTTP command");

    let ws_url = format!("{}/__mokksy/streams/{id}/ws", base.replacen("http", "ws", 1));
    let (mut ws, _) = tokio_tungstenite::connect_async(ws_url).await.unwrap();
    ws.send(Message::text(chunk.to_string())).await.unwrap();
    ws.send(Message::text(error.to_string())).await.unwrap();
    assert_eq!(
        read(&mut response, MALFORMED_SSE.len() + error_frame.len()).await,
        [MALFORMED_SSE, error_frame].concat()
    );
}

#[tokio::test]
async fn a_rejected_command_leaves_the_stream_usable() {
    // [SRV-146, SRV-112, SRV-114]
    let base = serve(mokksy::app()).await;
    register(&base, "/live", json!({"kind": "live", "framing": "raw"})).await;
    let (mut response, id) = open(&base, "/live").await;

    assert_eq!(send(&base, &id, json!({"action": "chunk", "dataBase64": "%%"})).await.0, 400);
    assert_eq!(send(&base, &id, json!({"action": "chunk", "data": "http"})).await.0, 204);
    assert_eq!(read(&mut response, 4).await, b"http");

    let ws_url = format!("{}/__mokksy/streams/{id}/ws", base.replacen("http", "ws", 1));
    let (mut ws, _) = tokio_tungstenite::connect_async(ws_url).await.unwrap();
    ws.send(Message::text(r#"{"action":"abort","data":"x"}"#)).await.unwrap();
    assert_eq!(ws.next().await.unwrap().unwrap().to_text().unwrap(), r#"{"error":"command rejected"}"#);
    ws.send(Message::text(r#"{"action":"chunk","data":"ws"}"#)).await.unwrap();
    assert_eq!(read(&mut response, 2).await, b"ws");
}

#[tokio::test]
async fn an_absent_payload_is_empty_null_is_null_and_empty_base64_is_empty() {
    // [SRV-146]
    let base = serve(mokksy::app()).await;
    let steps = json!([{"action": "chunk"}, {"action": "chunk", "data": null}, {"action": "chunk", "dataBase64": ""}]);
    register(&base, "/n", json!({"kind": "stream", "framing": "ndjson", "steps": steps})).await;
    assert_eq!(get_bytes(format!("{base}/n")).await.1, b"\nnull\n\n");
}

#[tokio::test]
async fn stream_and_live_content_type_can_be_overridden() {
    // [SRV-152]
    let base = serve(mokksy::app()).await;
    let broken = json!({"action": "chunk", "data": "data: {invalid json}\n\n"});
    let respond = json!({"kind": "stream", "framing": "raw", "contentType": "text/event-stream", "steps": [broken]});
    register(&base, "/broken-sse", respond).await;
    let (headers, body) = get_bytes(format!("{base}/broken-sse")).await;
    assert_eq!(headers["content-type"], "text/event-stream");
    assert_eq!(body, b"data: {invalid json}\n\n");

    register(&base, "/live", json!({"kind": "live", "framing": "raw", "contentType": "application/grpc"})).await;
    let (response, _) = open(&base, "/live").await;
    assert_eq!(response.headers()["content-type"], "application/grpc");

    let bad = json!({"path": "/bad", "respond": {"kind": "stream", "contentType": "a\nb", "steps": []}});
    let (status, body) = post(format!("{base}/__mokksy/stubs"), &bad).await;
    assert!(status == 400 && body.contains("invalid contentType"), "{body}");
}

#[tokio::test]
async fn raw_replies_carry_bytes_from_body_base64() {
    // [SRV-147]
    let base = serve(mokksy::app()).await;
    let all: Vec<u8> = (0..=255).collect();
    register(&base, "/bin", json!({"kind": "raw", "bodyBase64": b64(&all)})).await;
    let (headers, body) = get_bytes(format!("{base}/bin")).await;
    assert_eq!(headers["content-type"], "application/octet-stream");
    assert_eq!(body, all);

    register(&base, "/png", json!({"kind": "raw", "bodyBase64": b64(MALFORMED), "contentType": "image/png"})).await;
    let (headers, body) = get_bytes(format!("{base}/png")).await;
    assert_eq!(headers["content-type"], "image/png");
    assert_eq!(body, MALFORMED);

    for (respond, reason) in [
        (json!({"kind": "raw", "body": "a", "bodyBase64": "YQ=="}), "`body` and `bodyBase64` are mutually exclusive"),
        (json!({"kind": "raw", "bodyBase64": "%%"}), "invalid `bodyBase64`"),
    ] {
        let (status, body) = post(format!("{base}/__mokksy/stubs"), &json!({"path": "/x", "respond": respond})).await;
        assert!(status == 400 && body.contains(reason), "{respond} -> {status} {body}");
    }
}
