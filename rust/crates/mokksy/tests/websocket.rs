//! WebSocket stubs (`kind: "websocket"`): handshake, `open` steps, live commands, limits and events.
mod common;

use common::serve;
use futures_util::{SinkExt, StreamExt};
use serde_json::{json, Value};
use std::time::{Duration, Instant};
use tokio::net::TcpStream;
use tokio::time::{sleep, timeout};
use tokio_tungstenite::tungstenite::client::IntoClientRequest;
use tokio_tungstenite::tungstenite::protocol::frame::coding::CloseCode;
use tokio_tungstenite::tungstenite::protocol::CloseFrame;
use tokio_tungstenite::tungstenite::{Error, Message};
use tokio_tungstenite::{connect_async, MaybeTlsStream, WebSocketStream};

type Socket = WebSocketStream<MaybeTlsStream<TcpStream>>;

struct Server {
    url: String,
    http: reqwest::Client,
}

async fn server() -> Server {
    server_of(mokksy::app()).await
}

async fn server_of(app: axum::Router) -> Server {
    Server { url: serve(app).await, http: reqwest::Client::new() }
}

impl Server {
    async fn post(&self, path: &str, body: Value) -> reqwest::Response {
        self.http.post(format!("{}{path}", self.url)).json(&body).send().await.unwrap()
    }

    async fn get(&self, path: &str) -> Value {
        self.http.get(format!("{}{path}", self.url)).send().await.unwrap().json().await.unwrap()
    }

    async fn stub(&self, id: &str, path: &str, respond: Value) {
        let response = self.post("/__mokksy/stubs", json!({"id": id, "path": path, "respond": respond})).await;
        assert_eq!(response.status(), 201, "{}", response.text().await.unwrap());
    }

    fn ws_url(&self, path: &str) -> String {
        format!("{}{path}", self.url.replacen("http", "ws", 1))
    }

    /// Connects and returns the socket with its connection id.
    async fn connect(&self, path: &str) -> (Socket, String) {
        let (socket, response) = connect_async(self.ws_url(path)).await.unwrap();
        (socket, response.headers()["x-mokksy-stream-id"].to_str().unwrap().to_owned())
    }

    async fn command(&self, id: &str, command: Value) -> u16 {
        self.post(&format!("/__mokksy/streams/{id}/commands"), command).await.status().as_u16()
    }

    async fn events(&self, query: Value) -> Vec<Value> {
        self.post("/__mokksy/events/query", query).await.json().await.unwrap()
    }
}

async fn next(socket: &mut Socket) -> Option<Result<Message, Error>> {
    timeout(Duration::from_secs(5), socket.next()).await.expect("timed out waiting for a message")
}

async fn message(socket: &mut Socket) -> Message {
    next(socket).await.expect("connection ended").unwrap()
}

async fn closed_with(socket: &mut Socket) -> (u16, String) {
    match message(socket).await {
        Message::Close(Some(frame)) => (frame.code.into(), frame.reason.to_string()),
        other => panic!("expected a close frame, got {other:?}"),
    }
}

fn types(events: &[Value]) -> Vec<&str> {
    events.iter().map(|e| e["type"].as_str().unwrap()).collect()
}

#[tokio::test]
async fn open_steps_send_text_and_binary_frames_in_order_then_close() {
    // [SRV-170, SRV-172]
    let s = server().await;
    s.stub(
        "w",
        "/w",
        json!({"kind": "websocket", "delayMs": 60, "open": [
            {"action": "chunk", "data": "hi"},
            {"action": "chunk", "data": {"n": 1}, "delayMs": 60},
            {"action": "chunk", "dataBase64": "AP8="},
            {"action": "close", "reason": "bye"}
        ]}),
    )
    .await;

    let start = Instant::now();
    let (mut socket, _) = s.connect("/w").await;

    assert_eq!(message(&mut socket).await, Message::text("hi"));
    assert!(start.elapsed() >= Duration::from_millis(60), "respond.delayMs delays the first step");
    assert_eq!(message(&mut socket).await, Message::text(r#"{"n":1}"#));
    assert!(start.elapsed() >= Duration::from_millis(120), "per-step delay is honoured");
    assert_eq!(message(&mut socket).await, Message::binary(vec![0, 255]));
    assert_eq!(closed_with(&mut socket).await, (1000, "bye".into()), "a reason alone gets the normal code");
}

#[tokio::test]
async fn chunk_delay_separates_the_open_steps() {
    // [SRV-170]
    let s = server().await;
    let step = json!({"action": "chunk", "data": "x"});
    s.stub("cd", "/cd", json!({"kind": "websocket", "chunkDelayMs": 60, "open": [step, step]})).await;

    // timed from before the handshake, so a client that reads late cannot shorten the gap
    let start = Instant::now();
    let (mut socket, _) = s.connect("/cd").await;
    message(&mut socket).await;
    message(&mut socket).await;

    assert!(start.elapsed() >= Duration::from_millis(60), "{:?}", start.elapsed());
}

#[tokio::test]
async fn both_sides_can_send_large_messages_at_once() {
    // [SRV-170]
    const SIZE: usize = 8 * 1024 * 1024;
    let s = server_of(mokksy::app_with_limit(mokksy::default_registry(), 2 * SIZE)).await;
    let big = "x".repeat(SIZE);
    s.stub("big", "/big", json!({"kind": "websocket", "open": [{"action": "chunk", "data": big}]})).await;
    let (mut socket, _) = s.connect("/big").await;

    // the client reads only after its own message is out
    timeout(Duration::from_secs(10), socket.send(Message::text(big.clone()))).await.expect("deadlock").unwrap();

    assert_eq!(message(&mut socket).await.len(), SIZE);
}

#[tokio::test]
async fn a_large_message_over_the_limit_still_delivers_1009() {
    // [SRV-174]
    let s = server_of(mokksy::app_with_limit(mokksy::default_registry(), 512)).await;
    s.stub("lb", "/lb", json!({"kind": "websocket"})).await;
    let (socket, _) = s.connect("/lb").await;
    let (mut sink, mut messages) = socket.split();

    let mut sending = tokio::spawn(async move { sink.send(Message::text("x".repeat(8 * 1024 * 1024))).await });
    let close = timeout(Duration::from_secs(5), messages.next()).await.expect("no close frame");

    assert!(matches!(&close, Some(Ok(Message::Close(Some(f)))) if u16::from(f.code) == 1009), "{close:?}");
    // the server still holds the socket, so the client is not reset with the close frame on its way
    let early = timeout(Duration::from_millis(200), &mut sending).await;
    assert!(!matches!(early, Ok(Ok(Err(_)))), "{early:?}");
    sending.abort();
}

#[tokio::test]
async fn abort_drops_the_connection_without_a_close_frame() {
    // [SRV-172]
    let s = server().await;
    s.stub("a", "/a", json!({"kind": "websocket", "open": [{"action": "abort"}]})).await;

    let (mut socket, _) = s.connect("/a").await;

    let end = next(&mut socket).await;
    assert!(matches!(end, Some(Err(_)) | None), "{end:?}");
}

#[tokio::test]
async fn response_headers_apply_to_the_101() {
    // [SRV-170]
    let s = server().await;
    s.stub("h", "/h", json!({"kind": "websocket", "headers": {"sec-websocket-protocol": "v1.demo"}})).await;
    let mut request = s.ws_url("/h").into_client_request().unwrap();
    request.headers_mut().insert("sec-websocket-protocol", "v1.demo".parse().unwrap());

    let (_socket, response) = connect_async(request).await.unwrap();

    assert_eq!(response.status(), 101);
    assert_eq!(response.headers()["sec-websocket-protocol"], "v1.demo");
}

#[tokio::test]
async fn a_request_that_is_not_an_upgrade_gets_426() {
    // [SRV-170]
    let s = server().await;
    s.stub("u", "/u", json!({"kind": "websocket"})).await;

    let response = s.http.get(format!("{}/u", s.url)).send().await.unwrap();

    assert_eq!(response.status(), 426);
    assert_eq!(response.headers()["upgrade"], "websocket");
}

#[tokio::test]
async fn invalid_open_steps_are_rejected_at_registration() {
    // [SRV-172]
    let s = server().await;
    for (step, problem) in [
        (json!({"action": "error", "data": "x"}), "`error` and `event`"),
        (json!({"action": "chunk", "data": "x", "event": "e"}), "`error` and `event`"),
        (json!({"action": "close", "code": 1006}), "close code"),
        (json!({"action": "close", "reason": "x".repeat(124)}), "123 bytes"),
        (json!({"action": "close", "data": "x"}), "takes no `data`"),
    ] {
        let stub = json!({"path": "/bad", "respond": {"kind": "websocket", "open": [step]}});
        let response = s.post("/__mokksy/stubs", stub).await;
        assert_eq!(response.status(), 400, "{step}");
        let error: Value = response.json().await.unwrap();
        assert!(error["error"].as_str().unwrap().contains(problem), "{step}: {error}");
    }
}

#[tokio::test]
async fn open_sockets_are_listed_and_take_live_commands() {
    // [SRV-172, SRV-173]
    let s = server().await;
    s.stub("l", "/l", json!({"kind": "websocket"})).await;
    let (mut socket, id) = s.connect("/l").await;

    let listed = s.get("/__mokksy/streams?path=/l").await;
    assert_eq!(listed, json!([{"id": id, "path": "/l", "stubId": "l", "kind": "websocket"}]));
    for bad in [json!({"action": "error"}), json!({"action": "chunk", "event": "e"})] {
        assert_eq!(s.command(&id, bad.clone()).await, 400, "{bad}");
    }
    assert_eq!(s.command(&id, json!({"action": "chunk", "data": "one"})).await, 204);
    assert_eq!(message(&mut socket).await, Message::text("one"));

    let (mut control, _) = connect_async(s.ws_url(&format!("/__mokksy/streams/{id}/ws"))).await.unwrap();
    control.send(Message::text(r#"{"action":"close","code":1000,"reason":"done"}"#)).await.unwrap();

    assert_eq!(closed_with(&mut socket).await, (1000, "done".into()));
    assert_eq!(s.get("/__mokksy/streams?path=/l").await, json!([]));
}

#[tokio::test]
async fn http_streams_take_no_close_code() {
    // [SRV-146]
    let s = server().await;
    s.stub("x", "/x", json!({"kind": "live"})).await;
    let response = s.http.get(format!("{}/x", s.url)).send().await.unwrap();
    let id = response.headers()["x-mokksy-stream-id"].to_str().unwrap();

    assert_eq!(s.command(id, json!({"action": "close", "code": 1000})).await, 400);
    assert_eq!(s.command(id, json!({"action": "close"})).await, 204);
}

#[tokio::test]
async fn a_message_over_the_body_limit_closes_1009() {
    // [SRV-174]
    let s = server_of(mokksy::app_with_limit(mokksy::default_registry(), 512)).await;
    s.stub("b", "/b", json!({"kind": "websocket"})).await;
    let (mut socket, id) = s.connect("/b").await;
    socket.send(Message::text("x".repeat(512))).await.unwrap();

    socket.send(Message::text("x".repeat(513))).await.unwrap();

    assert_eq!(closed_with(&mut socket).await.0, 1009);
    let events = s.events(json!({"stream": id, "type": "close"})).await;
    assert_eq!(events[0]["code"], 1009);
}

#[tokio::test]
async fn reset_clearing_and_removal_close_sockets_with_1001() {
    // [SRV-175]
    let s = server().await;
    let going_away: u16 = CloseCode::Away.into();
    for (scope, end) in [("r", "reset"), ("c", "clear"), ("d", "remove")] {
        let stub = json!({"id": scope, "path": "/g", "respond": {"kind": "websocket"}});
        assert_eq!(s.post(&format!("/__mokksy/stubs?scope={scope}"), stub).await.status(), 201);
        let (mut socket, id) = s.connect(&format!("/__scope/{scope}/g")).await;
        let admin = format!("{}/__mokksy", s.url);
        let call = match end {
            "reset" => s.http.post(format!("{admin}/reset?scope={scope}")),
            "clear" => s.http.delete(format!("{admin}/stubs?scope={scope}")),
            _ => s.http.delete(format!("{admin}/stubs/{scope}?scope={scope}")),
        };

        assert_eq!(call.send().await.unwrap().status(), 204);

        assert_eq!(closed_with(&mut socket).await.0, going_away, "{end}");
        let closes = s.events(json!({"stream": id, "type": "close"})).await;
        match end {
            "reset" => assert_eq!(s.events(json!({"stream": id})).await, Vec::<Value>::new()),
            _ => assert_eq!(closes.iter().map(|e| &e["code"]).collect::<Vec<_>>(), [&json!(1001)], "{end}"),
        }
    }
}

#[tokio::test]
async fn events_of_a_scoped_connection_carry_its_scope() {
    // [SRV-160]
    let s = server().await;
    s.stub("sc", "/sc", json!({"kind": "websocket", "open": [{"action": "chunk", "data": "a"}, {"action": "close"}]}))
        .await;
    let (mut socket, id) = s.connect("/__scope/blue/sc").await;
    while next(&mut socket).await.is_some() {}

    let events: Vec<Value> =
        s.post("/__mokksy/events/query?scope=blue", json!({"stream": id})).await.json().await.unwrap();

    assert_eq!(types(&events), ["open", "sent", "close"]);
    assert!(events.iter().all(|e| e["scope"] == "blue" && e["path"] == "/sc"), "{events:?}");
}

#[tokio::test]
async fn a_reset_during_the_open_steps_leaves_no_events_of_the_connection() {
    // [SRV-175]
    let s = server().await;
    let stub = json!({"path": "/many", "respond": {"kind": "websocket", "chunkDelayMs": 1,
        "open": vec![json!({"action": "chunk", "data": "x"}); 500]}});
    assert_eq!(s.post("/__mokksy/stubs?scope=many", stub).await.status(), 201);
    let (mut socket, id) = s.connect("/__scope/many/many").await;
    message(&mut socket).await;

    assert_eq!(s.post("/__mokksy/reset?scope=many", json!({})).await.status(), 204);

    while !matches!(message(&mut socket).await, Message::Close(_)) {}
    assert_eq!(s.events(json!({"stream": id})).await, Vec::<Value>::new());
}

#[tokio::test]
async fn an_open_socket_keeps_its_stub_id() {
    // [SRV-22]
    let s = server().await;
    let stub = json!({"id": "held", "path": "/held", "once": true, "respond": {"kind": "websocket"}});
    assert_eq!(s.post("/__mokksy/stubs", stub.clone()).await.status(), 201);
    let (mut socket, id) = s.connect("/held").await;
    s.http.delete(format!("{}/__mokksy/requests", s.url)).send().await.unwrap();

    let refused = s.post("/__mokksy/stubs", stub.clone()).await;
    assert_eq!(refused.status(), 400);
    let error: Value = refused.json().await.unwrap();
    assert!(error["error"].as_str().unwrap().contains("open stream"), "{error}");

    assert_eq!(s.command(&id, json!({"action": "close"})).await, 204);
    while next(&mut socket).await.is_some() {}
    s.http.delete(format!("{}/__mokksy/requests", s.url)).send().await.unwrap();
    assert_eq!(s.post("/__mokksy/stubs", stub).await.status(), 201);
}

#[tokio::test]
async fn events_record_open_sent_and_close_of_a_connection() {
    // [SRV-160, SRV-161]
    let s = server().await;
    s.stub("e", "/e", json!({"kind": "websocket", "open": [{"action": "chunk", "data": {"n": 1}}]})).await;
    let (mut socket, id) = s.connect("/e?room=7").await;
    message(&mut socket).await;
    socket.send(Message::text("from the client")).await.unwrap();
    socket.close(Some(CloseFrame { code: CloseCode::Normal, reason: "done".into() })).await.unwrap();
    while next(&mut socket).await.is_some() {}

    let events = s.events(json!({"stream": id})).await;

    assert_eq!(types(&events), ["open", "sent", "close"]);
    for event in &events {
        assert_eq!(
            (&event["path"], &event["query"], &event["matchedStub"]),
            (&json!("/e"), &json!("room=7"), &json!("e"))
        );
    }
    assert_eq!(events[1]["body"], json!({"n": 1}));
    assert_eq!((&events[2]["code"], &events[2]["reason"]), (&json!(1000), &json!("done")));
    assert_eq!(s.events(json!({"type": "sent", "match": [{"path": "/n", "equals": 1}]})).await.len(), 1);
    // only the handshake is a request
    assert_eq!(s.get("/__mokksy/requests").await.as_array().unwrap().len(), 1);
    assert_eq!(s.get("/__mokksy/unmatched").await, json!([]));
    assert_eq!(s.get("/__mokksy/stubs/e").await["matchCount"], 1);
}

#[tokio::test]
async fn a_dropped_client_records_a_close_without_a_code() {
    // [SRV-160]
    let s = server().await;
    s.stub("d", "/d", json!({"kind": "websocket"})).await;
    let (socket, id) = s.connect("/d").await;

    drop(socket);

    for _ in 0..100 {
        let closes = s.events(json!({"stream": id, "type": "close"})).await;
        if let Some(close) = closes.first() {
            assert_eq!(close["code"], Value::Null);
            return;
        }
        sleep(Duration::from_millis(20)).await;
    }
    panic!("no close event");
}
