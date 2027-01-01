//! WebSocket stubs (`kind: "websocket"`): handshake, `open` steps, message stubs, live commands, limits and events.
mod common;

use common::serve;
use futures_util::{SinkExt, StreamExt};
use mokksy_core::plan::{ByteFrame, Plan, Step};
use mokksy_core::registry::Registry;
use mokksy_core::request::Request;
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

    async fn stub(&self, id: &str, path: &str, reply: Value) {
        let response = self.post("/__mokksy/stubs", json!({"id": id, "path": path, "reply": reply})).await;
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
            {"action": "send", "data": "hi"},
            {"action": "send", "data": {"n": 1}, "delayMs": 60},
            {"action": "send", "dataBase64": "AP8="},
            {"action": "close", "reason": "bye"}
        ]}),
    )
    .await;

    let start = Instant::now();
    let (mut socket, _) = s.connect("/w").await;

    assert_eq!(message(&mut socket).await, Message::text("hi"));
    assert!(start.elapsed() >= Duration::from_millis(60), "reply.delayMs delays the first step");
    assert_eq!(message(&mut socket).await, Message::text(r#"{"n":1}"#));
    assert!(start.elapsed() >= Duration::from_millis(120), "per-step delay is honoured");
    assert_eq!(message(&mut socket).await, Message::binary(vec![0, 255]));
    assert_eq!(closed_with(&mut socket).await, (1000, "bye".into()), "a reason alone gets the normal code");
}

#[tokio::test]
async fn chunk_delay_separates_the_open_steps() {
    // [SRV-170]
    let s = server().await;
    let step = json!({"action": "send", "data": "x"});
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
    s.stub("big", "/big", json!({"kind": "websocket", "open": [{"action": "send", "data": big}]})).await;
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
        (json!({"action": "send", "data": "x", "event": "e"}), "`error` and `event`"),
        (json!({"action": "close", "code": 1006}), "close code"),
        (json!({"action": "close", "reason": "x".repeat(124)}), "123 bytes"),
        (json!({"action": "close", "data": "x"}), "takes no `data`"),
    ] {
        let stub = json!({"path": "/bad", "reply": {"kind": "websocket", "open": [step]}});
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
    for bad in [json!({"action": "error"}), json!({"action": "send", "event": "e"})] {
        assert_eq!(s.command(&id, bad.clone()).await, 400, "{bad}");
    }
    assert_eq!(s.command(&id, json!({"action": "send", "data": "one"})).await, 204);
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
        let stub = json!({"id": scope, "path": "/g", "reply": {"kind": "websocket"}});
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
    s.stub("sc", "/sc", json!({"kind": "websocket", "open": [{"action": "send", "data": "a"}, {"action": "close"}]}))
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
    let stub = json!({"path": "/many", "reply": {"kind": "websocket", "chunkDelayMs": 1,
        "open": vec![json!({"action": "send", "data": "x"}); 500]}});
    assert_eq!(s.post("/__mokksy/stubs?scope=many", stub).await.status(), 201);
    let (mut socket, id) = s.connect("/__scope/many/many").await;
    message(&mut socket).await;

    assert_eq!(s.post("/__mokksy/reset?scope=many", json!({})).await.status(), 204);

    while !matches!(message(&mut socket).await, Message::Close(_)) {}
    assert_eq!(s.events(json!({"stream": id})).await, Vec::<Value>::new());
}

#[tokio::test]
async fn a_generated_stub_id_skips_one_held_by_an_open_socket() {
    // [SRV-21, SRV-22]
    let s = server().await;
    let stub = json!({"id": "stub-0", "path": "/generated", "once": true, "reply": {"kind": "websocket"}});
    assert_eq!(s.post("/__mokksy/stubs", stub).await.status(), 201);
    let _open = s.connect("/generated").await;
    s.http.delete(format!("{}/__mokksy/requests", s.url)).send().await.unwrap();

    let unnamed = json!({"path": "/other", "reply": {"kind": "websocket"}});
    let created: Value = s.post("/__mokksy/stubs", unnamed).await.json().await.unwrap();
    assert_ne!(created["id"], "stub-0");
}

#[tokio::test]
async fn an_open_socket_keeps_its_stub_id() {
    // [SRV-22]
    let s = server().await;
    let stub = json!({"id": "held", "path": "/held", "once": true, "reply": {"kind": "websocket"}});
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
async fn events_record_open_sent_received_and_close_of_a_connection() {
    // [SRV-160, SRV-161]
    let s = server().await;
    s.stub("e", "/e", json!({"kind": "websocket", "open": [{"action": "send", "data": {"n": 1}}]})).await;
    let (mut socket, id) = s.connect("/e?room=7").await;
    message(&mut socket).await;
    socket.send(Message::text("from the client")).await.unwrap();
    socket.close(Some(CloseFrame { code: CloseCode::Normal, reason: "done".into() })).await.unwrap();
    while next(&mut socket).await.is_some() {}

    let events = s.events(json!({"stream": id})).await;

    assert_eq!(types(&events), ["open", "sent", "received", "close"]);
    for event in &events {
        let stub = if event["type"] == "received" { Value::Null } else { json!("e") };
        assert_eq!((&event["path"], &event["query"], &event["matchedStub"]), (&json!("/e"), &json!("room=7"), &stub));
    }
    assert_eq!(events[1]["body"], json!({"n": 1}));
    assert_eq!(events[2]["body"], json!("from the client"));
    assert_eq!((&events[3]["code"], &events[3]["reason"]), (&json!(1000), &json!("done")));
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

/// A stub of `path` that replies `reply` to the messages meeting `extra`.
fn reply_stub(id: &str, path: &str, reply: &str, extra: Value) -> Value {
    let steps = json!([{"action": "send", "data": reply}]);
    let mut stub = json!({"id": id, "path": path, "reply": {"kind": "websocketMessage", "steps": steps}});
    stub.as_object_mut().unwrap().extend(extra.as_object().unwrap().clone());
    stub
}

async fn exchange(socket: &mut Socket, text: &str) -> String {
    socket.send(Message::text(text)).await.unwrap();
    message(socket).await.into_text().unwrap().to_string()
}

impl Server {
    async fn register(&self, query: &str, stub: Value) {
        let response = self.post(&format!("/__mokksy/stubs{query}"), stub).await;
        assert_eq!(response.status(), 201, "{}", response.text().await.unwrap());
    }

    /// Events of the query, once `count` of them exist.
    async fn awaited_events(&self, query: Value, count: usize) -> Vec<Value> {
        for _ in 0..100 {
            let events = self.events(query.clone()).await;
            if events.len() >= count {
                return events;
            }
            sleep(Duration::from_millis(20)).await;
        }
        panic!("no {count} events for {query}");
    }
}

#[tokio::test]
async fn messages_are_ranked_like_requests_and_replied_to_in_order() {
    // [SRV-171]
    let s = server().await;
    s.stub("m", "/m", json!({"kind": "websocket", "open": [{"action": "send", "data": "ready", "delayMs": 50}]})).await;
    let slow = json!({"kind": "websocketMessage", "delayMs": 80, "steps": [{"action": "send", "data": "slow"}]});
    s.register("", json!({"id": "slow", "path": "/m", "reply": slow, "bodyContains": ["slow"]})).await;
    s.register("", reply_stub("any", "/m", "any", json!({}))).await;
    let typed = json!({"match": [{"path": "/type", "equals": "hi"}]});
    s.register("", reply_stub("typed", "/m", "typed", typed)).await;
    s.register("", reply_stub("first", "/m", "low", json!({"bodyContains": ["urgent"]}))).await;
    s.register("", reply_stub("high", "/m", "high", json!({"bodyContains": ["urgent"], "priority": 5}))).await;
    let (mut socket, _) = s.connect("/m").await;

    for text in ["slow", r#"{"type":"hi"}"#, "urgent"] {
        socket.send(Message::text(text)).await.unwrap();
    }
    socket.send(Message::binary(b"other".to_vec())).await.unwrap();

    for expected in ["ready", "slow", "typed", "high", "any"] {
        assert_eq!(message(&mut socket).await, Message::text(expected));
    }
}

#[tokio::test]
async fn a_once_message_stub_serves_one_message_across_sockets_and_stubs_can_come_late() {
    // [SRV-171]
    let s = server().await;
    s.stub("o", "/o", json!({"kind": "websocket"})).await;
    let (mut one, _) = s.connect("/o").await;
    let (mut two, _) = s.connect("/o").await;

    s.register("", reply_stub("rest", "/o", "rest", json!({"priority": -1}))).await;
    s.register("", reply_stub("once", "/o", "once", json!({"once": true}))).await;

    assert_eq!(exchange(&mut one, "a").await, "once");
    assert_eq!(exchange(&mut two, "b").await, "rest");
}

#[tokio::test]
async fn message_stubs_of_a_scope_serve_only_its_sockets() {
    // [SRV-171]
    let s = server().await;
    s.stub("sh", "/sh", json!({"kind": "websocket"})).await;
    s.register("", reply_stub("shared", "/sh", "shared", json!({}))).await;
    s.register("?scope=red", reply_stub("red", "/sh", "red", json!({}))).await;

    let (mut red, _) = s.connect("/__scope/red/sh").await;
    let (mut blue, _) = s.connect("/__scope/blue/sh").await;

    assert_eq!(exchange(&mut red, "x").await, "red");
    assert_eq!(exchange(&mut blue, "x").await, "shared");
}

#[tokio::test]
async fn http_requests_and_messages_never_match_each_others_stubs() {
    // [SRV-171, SRV-176]
    let s = server().await;
    s.register("", reply_stub("msg", "/iso-msg", "reply", json!({"method": "GET"}))).await;
    let raw = json!({"kind": "raw"});
    // "http" meets the message below in full, "near" meets more of it than "msg" does but not all
    for (id, needle) in [("http", "{}"), ("near", "absent")] {
        s.register("", json!({"id": id, "path": "/iso-hs", "method": "GET", "bodyContains": [needle], "reply": raw}))
            .await;
    }
    s.stub("hs", "/iso-hs", json!({"kind": "websocket"})).await;

    // no request is served by the message stub, or names it as closest
    for request in [s.http.get(format!("{}/iso-msg", s.url)), s.http.post(format!("{}/iso-msg", s.url))] {
        let response = request.send().await.unwrap();
        assert_eq!(response.status(), 404);
        assert_ne!(response.json::<Value>().await.unwrap()["closestStub"]["id"], "msg");
    }
    assert!(connect_async(s.ws_url("/iso-msg")).await.is_err());

    let (mut socket, id) = s.connect("/iso-hs").await;
    socket.send(Message::text("{}")).await.unwrap();
    let received = s.awaited_events(json!({"stream": id, "type": "received"}), 1).await;
    assert_eq!(received[0]["matchedStub"], Value::Null);
    assert_eq!(received[0]["closestStub"]["id"], "msg");
    assert_eq!(s.get("/__mokksy/stubs/http").await["matchCount"], 0);
    // nothing was sent for the unmatched message
    assert_eq!(s.command(&id, json!({"action": "close"})).await, 204);
    assert!(matches!(message(&mut socket).await, Message::Close(_)));
}

#[tokio::test]
async fn matched_messages_are_counted_and_journaled_for_their_stub() {
    // [SRV-160, SRV-161, SRV-176, SRV-22]
    let s = server().await;
    s.stub("c", "/c", json!({"kind": "websocket"})).await;
    let stub = reply_stub("counted", "/c", "pong", json!({"bodyContains": ["ping"]}));
    s.register("", stub.clone()).await;
    let (mut socket, id) = s.connect("/c").await;

    exchange(&mut socket, "ping 1").await;
    exchange(&mut socket, "ping 2").await;
    socket.send(Message::text("unknown")).await.unwrap();
    s.awaited_events(json!({"stream": id, "type": "received"}), 3).await;

    let events = s.events(json!({"stub": "counted"})).await;
    assert_eq!(types(&events), ["received", "sent", "received", "sent"]);
    assert_eq!((&events[0]["body"], &events[1]["body"]), (&json!("ping 1"), &json!("pong")));
    let served = s.http.get(format!("{}/__mokksy/requests?stub=counted", s.url)).send().await.unwrap();
    assert_eq!(served.headers()["x-mokksy-count"], "2");
    let served = served.json::<Vec<Value>>().await.unwrap();
    assert_eq!(types(&served), ["received", "received"], "the handshake and the replies are not listed");
    assert_eq!(s.get("/__mokksy/stubs/counted").await["matchCount"], 2);
    // the unmatched message is listed for the stub it came closest to, and only there
    let missed = s.get("/__mokksy/unmatched?stub=counted").await;
    assert_eq!((missed.as_array().unwrap().len(), &missed[0]["body"]), (1, &json!("unknown")));
    assert_eq!(s.get("/__mokksy/requests").await.as_array().unwrap().len(), 1);
    assert_eq!(s.get("/__mokksy/unmatched").await, json!([]));

    let removed = s.http.delete(format!("{}/__mokksy/stubs/counted", s.url)).send().await.unwrap();
    assert_eq!(removed.status(), 204);
    assert_eq!(s.post("/__mokksy/stubs", stub).await.status(), 400, "the journal still names the id");
}

#[tokio::test]
async fn a_message_sends_the_webhooks_of_its_stub() {
    // [SRV-171]
    let s = server().await;
    s.stub("wh", "/wh", json!({"kind": "websocket"})).await;
    let then = json!([{"action": "webhook", "url": format!("{}/hook", s.url)}]);
    s.register("", reply_stub("hooked", "/wh", "ok", json!({"then": then}))).await;
    let (mut socket, _) = s.connect("/wh").await;

    exchange(&mut socket, "go").await;

    s.awaited_events(json!({"stub": "hooked", "type": "webhook"}), 1).await;
}

#[tokio::test]
async fn replies_without_delay_keep_up_with_messages_sent_back_to_back() {
    // [SRV-171, SRV-174]
    let s = server().await;
    s.stub("bb", "/bb", json!({"kind": "websocket"})).await;
    s.register("", reply_stub("fast", "/bb", "ok", json!({}))).await;
    let (mut socket, _) = s.connect("/bb").await;

    for _ in 0..200 {
        socket.send(Message::text("x")).await.unwrap();
    }

    for i in 0..200 {
        assert_eq!(message(&mut socket).await, Message::text("ok"), "reply {i}");
    }
}

#[tokio::test]
async fn too_many_pending_replies_close_1008() {
    // [SRV-174]
    let s = server().await;
    s.stub("p", "/p", json!({"kind": "websocket"})).await;
    let later = json!({"kind": "websocketMessage", "delayMs": 60_000, "steps": [{"action": "send", "data": "x"}]});
    s.register("", json!({"path": "/p", "reply": later})).await;
    let (mut socket, id) = s.connect("/p").await;

    for _ in 0..40 {
        socket.send(Message::text("x")).await.unwrap();
    }

    assert_eq!(closed_with(&mut socket).await, (1008, "too many pending replies".into()));
    assert_eq!(s.events(json!({"stream": id, "type": "close"})).await[0]["code"], 1008);
}

/// An extension's kind: it only returns [`Plan::Reply`], built from the message.
fn echo_type(spec: &Value, request: &Request, _: u64) -> Result<Plan, String> {
    let reply = |data: String| {
        let frame = ByteFrame { data: data.into_bytes(), ..Default::default() };
        Step::Chunk { delay_ms: 0, frame, binary: false, error: false }
    };
    match request.value()["type"].as_str() {
        Some("fail") => Err("cannot answer".into()),
        Some("body") => Ok(Plan::json(200, &json!({}))),
        kind => {
            let text =
                format!("{}:{}:{}", spec["prefix"], kind.unwrap_or("none"), request.stream.as_deref().unwrap_or(""));
            Ok(Plan::Reply { steps: vec![reply(text)] })
        }
    }
}

fn custom_registry() -> Registry {
    let mut registry = mokksy::default_registry();
    registry.add("test.echo", echo_type);
    registry.add("test.fickle", |_, request, _| match request.path.as_str() {
        "" => Ok(Plan::json(200, &json!({}))),
        _ => Ok(Plan::Reply { steps: Vec::new() }),
    });
    registry
}

#[tokio::test]
async fn a_custom_kind_replies_from_the_message_and_fails_safely() {
    // [SRV-171]
    let s = server_of(mokksy::app_with(custom_registry())).await;
    s.stub("x", "/x", json!({"kind": "websocket"})).await;
    s.stub("echo", "/x", json!({"kind": "test.echo", "prefix": 1})).await;
    let (mut socket, id) = s.connect("/x").await;
    assert_eq!(exchange(&mut socket, r#"{"type":"a"}"#).await, format!("1:a:{id}"));

    for failing in ["fail", "body"] {
        let (mut socket, _) = s.connect("/x").await;
        socket.send(Message::text(format!(r#"{{"type":"{failing}"}}"#))).await.unwrap();
        assert_eq!(closed_with(&mut socket).await, (1011, "the message stub failed".into()), "{failing}");
    }

    s.stub("fickle", "/f", json!({"kind": "test.fickle"})).await;
    assert_eq!(s.http.get(format!("{}/f", s.url)).send().await.unwrap().status(), 500);
}

#[tokio::test]
async fn open_sockets_are_listed_in_opening_order() {
    // [SRV-111, SRV-173]
    let s = server().await;
    s.stub("o", "/o", json!({"kind": "websocket"})).await;
    let mut sockets = Vec::new();
    let mut opened = Vec::new();
    // past stream-9, where ids stop sorting as text
    for _ in 0..12 {
        let (socket, id) = s.connect("/o").await;
        sockets.push(socket);
        opened.push(id);
    }

    let listed = s.get("/__mokksy/streams").await;
    let listed: Vec<_> = listed.as_array().unwrap().iter().map(|o| o["id"].as_str().unwrap().to_owned()).collect();

    assert_eq!(listed, opened);
}

#[tokio::test]
async fn dropped_unmatched_messages_are_reported_only_for_a_stub() {
    // [SRV-143, SRV-150]
    let limits = mokksy::JournalLimits { max_entries: 8, ..Default::default() };
    let app = mokksy::app_with_journal_limits(mokksy::default_registry(), mokksy::DEFAULT_MAX_BODY_BYTES, limits);
    let s = server_of(app.unwrap()).await;
    s.stub("d", "/d", json!({"kind": "websocket"})).await;
    s.register("", reply_stub("dm", "/d", "pong", json!({"bodyContains": ["ping"]}))).await;
    let (mut socket, id) = s.connect("/d").await;
    for _ in 0..20 {
        socket.send(Message::text("unknown")).await.unwrap();
    }
    exchange(&mut socket, "ping").await;
    s.awaited_events(json!({"stream": id, "type": "sent"}), 1).await;
    let dropped = |query: &str| {
        let request = s.http.get(format!("{}/__mokksy/unmatched{query}", s.url)).send();
        async { request.await.unwrap().headers().get("mokksy-journal-dropped-unmatched").cloned() }
    };

    assert!(dropped("?stub=dm").await.is_some());
    assert_eq!(dropped("").await, None, "verifyNoUnexpectedRequests does not see messages");
}

#[tokio::test]
async fn a_reply_plays_before_a_command_sent_after_its_message_was_received() {
    // [SRV-171, SRV-173]
    let s = server().await;
    let open = json!([{"action": "send", "data": "ready", "delayMs": 500}]);
    s.stub("o", "/order", json!({"kind": "websocket", "open": open})).await;
    s.register("", reply_stub("re", "/order", "reply", json!({}))).await;

    // many sockets, over both command channels, so an order left to chance cannot pass
    let sockets = (0..20).map(|i| {
        let s = &s;
        async move {
            let (mut socket, id) = s.connect("/order").await;
            socket.send(Message::text("x")).await.unwrap();
            s.awaited_events(json!({"stream": id, "type": "received"}), 1).await;
            let close = json!({"action": "close", "code": 1000, "reason": "done"});
            if i % 2 == 0 {
                assert_eq!(s.command(&id, close).await, 204);
            } else {
                let url = s.ws_url(&format!("/__mokksy/streams/{id}/ws"));
                let (mut control, _) = connect_async(url).await.unwrap();
                control.send(Message::text(close.to_string())).await.unwrap();
            }
            assert_eq!(message(&mut socket).await, Message::text("ready"));
            assert_eq!(message(&mut socket).await, Message::text("reply"), "socket {i}");
            assert_eq!(closed_with(&mut socket).await, (1000, "done".into()));
        }
    });
    futures_util::future::join_all(sockets).await;
}

#[tokio::test]
async fn message_events_say_whether_the_frame_was_binary() {
    // [SRV-160, SRV-176]
    let s = server().await;
    let open = json!([{"action": "send", "data": "a"}, {"action": "send", "dataBase64": "Yg=="}]);
    s.stub("f", "/f", json!({"kind": "websocket", "open": open})).await;
    s.register("", reply_stub("fr", "/f", "ok", json!({"bodyContains": ["hit"]}))).await;
    let (mut socket, id) = s.connect("/f").await;
    message(&mut socket).await;
    message(&mut socket).await;
    socket.send(Message::binary(b"hit".to_vec())).await.unwrap();
    message(&mut socket).await;
    socket.send(Message::text("miss")).await.unwrap();

    let events = s.awaited_events(json!({"stream": id}), 6).await;

    assert_eq!(types(&events), ["open", "sent", "sent", "received", "sent", "received"]);
    let binary: Vec<_> = events.iter().map(|e| e.get("binary").cloned()).collect();
    let (no, yes) = (Some(json!(false)), Some(json!(true)));
    assert_eq!(binary, [None, no.clone(), yes.clone(), yes.clone(), no.clone(), no.clone()]);
    assert_eq!(s.get("/__mokksy/requests?stub=fr").await[0]["binary"], true);
    assert_eq!(s.get("/__mokksy/unmatched?stub=fr").await[0]["binary"], false);
    assert_eq!(s.get("/__mokksy/requests").await[0].get("binary"), None);
}

#[tokio::test]
async fn a_message_that_was_never_written_is_not_recorded_as_sent() {
    // [SRV-160]
    const SIZE: usize = 16 * 1024 * 1024;
    let s = server_of(mokksy::app_with_limit(mokksy::default_registry(), 2 * SIZE)).await;
    s.stub("nr", "/nr", json!({"kind": "websocket", "open": [{"action": "send", "data": "x".repeat(SIZE)}]})).await;
    let (socket, id) = s.connect("/nr").await;

    // the client never reads, so the write cannot finish before the connection is dropped
    sleep(Duration::from_millis(200)).await;
    assert_eq!(types(&s.events(json!({"stream": id})).await), ["open"], "nothing is recorded while the write waits");
    drop(socket);

    s.awaited_events(json!({"stream": id, "type": "close"}), 1).await;
    assert_eq!(types(&s.events(json!({"stream": id})).await), ["open", "close"]);
}

/// A connection of either kind whose writer takes its first live command only after `delay_ms`.
async fn held_stream(s: &Server, kind: &str, delay_ms: u64) -> (String, Held) {
    let path = format!("/held-{kind}");
    let mut reply = json!({"kind": kind, "delayMs": delay_ms});
    if kind == "websocket" {
        reply["open"] = json!([{"action": "send", "data": "open"}]);
    }
    s.stub(kind, &path, reply).await;
    if kind == "websocket" {
        let (socket, id) = s.connect(&path).await;
        return (id, Held::Socket(Box::new(socket)));
    }
    let response = s.http.get(format!("{}{path}", s.url)).send().await.unwrap();
    let id = response.headers()["x-mokksy-stream-id"].to_str().unwrap().to_owned();
    (id, Held::Response(response))
}

enum Held {
    Socket(Box<Socket>),
    Response(reqwest::Response),
}

#[tokio::test]
async fn the_control_channel_rejects_the_action_chunk_and_stays_open() {
    // [SRV-185, SRV-114]
    let s = server().await;
    s.stub("ctl", "/ctl", json!({"kind": "websocket"})).await;
    let (mut socket, id) = s.connect("/ctl").await;
    let (mut control, _) = connect_async(s.ws_url(&format!("/__mokksy/streams/{id}/ws"))).await.unwrap();

    control.send(Message::text(r#"{"action":"chunk","data":"a"}"#)).await.unwrap();
    let reply: Value = serde_json::from_str(message(&mut control).await.to_text().unwrap()).unwrap();
    assert!(reply["error"].as_str().unwrap().contains("unknown action `chunk`, expected send"), "{reply}");

    control.send(Message::text(r#"{"action":"send","data":"b"}"#)).await.unwrap();
    assert_eq!(message(&mut socket).await, Message::text("b"));
}

#[tokio::test]
async fn pending_live_commands_are_limited_in_number() {
    // [SRV-116]
    let s = server().await;
    for kind in ["live", "websocket"] {
        let (id, _held) = held_stream(&s, kind, 60_000).await;
        let chunk = json!({"action": "send", "data": "x"});
        for i in 0..10_000 {
            assert_eq!(s.command(&id, chunk.clone()).await, 204, "{kind} command {i}");
        }

        let refused = s.post(&format!("/__mokksy/streams/{id}/commands"), chunk.clone()).await;
        assert_eq!(refused.status(), 429, "{kind}");
        let error: Value = refused.json().await.unwrap();
        assert!(error["error"].as_str().unwrap().contains("10000 commands"), "{error}");
        let (mut control, _) = connect_async(s.ws_url(&format!("/__mokksy/streams/{id}/ws"))).await.unwrap();
        control.send(Message::text(chunk.to_string())).await.unwrap();
        let reply: Value = serde_json::from_str(message(&mut control).await.to_text().unwrap()).unwrap();
        assert!(reply["error"].as_str().unwrap().contains("10000 commands"), "{reply}");
        assert_eq!(s.get(&format!("/__mokksy/streams?path=/held-{kind}")).await[0]["id"], id);
    }
}

#[tokio::test]
async fn pending_live_payloads_are_limited_in_bytes_until_the_writer_takes_them() {
    // [SRV-116]
    let s = server_of(mokksy::app_with_limit(mokksy::default_registry(), 4096)).await;
    for kind in ["live", "websocket"] {
        let (id, held) = held_stream(&s, kind, 1000).await;
        // 16 of these fit into 16 times the body limit
        let chunk = json!({"action": "send", "data": "x".repeat(4000)});
        for i in 0..16 {
            assert_eq!(s.command(&id, chunk.clone()).await, 204, "{kind} command {i}");
        }
        assert_eq!(s.command(&id, chunk.clone()).await, 429, "{kind}");

        match held {
            Held::Socket(mut socket) => {
                assert_eq!(message(&mut socket).await.len(), 4);
                for _ in 0..16 {
                    assert_eq!(message(&mut socket).await.len(), 4000);
                }
                assert_eq!(s.command(&id, chunk).await, 204, "{kind}");
            }
            Held::Response(mut response) => {
                let mut read = 0;
                while read < 16 * 4000 {
                    read += response.chunk().await.unwrap().expect("open").len();
                }
                assert_eq!(s.command(&id, chunk).await, 204, "{kind}");
            }
        }
    }
}

#[tokio::test]
async fn commands_to_a_client_that_never_reads_are_refused_once_the_queue_is_full() {
    // [SRV-116]
    let s = server_of(mokksy::app_with_limit(mokksy::default_registry(), 64 * 1024)).await;
    s.stub("stuck", "/stuck", json!({"kind": "websocket"})).await;
    let (_unread, id) = s.connect("/stuck").await;
    let chunk = json!({"action": "send", "data": "x".repeat(60 * 1024)});

    // far more than the socket buffers and the queue hold together
    for _ in 0..2000 {
        match s.command(&id, chunk.clone()).await {
            204 => {}
            status => return assert_eq!(status, 429),
        }
    }
    panic!("no command was refused");
}

#[tokio::test]
async fn a_close_is_read_while_a_long_script_is_being_written() {
    // [SRV-174]
    let s = server().await;
    let chunks = vec![json!({"action": "send", "data": "x"}); 20_000];
    s.stub("long", "/long", json!({"kind": "websocket", "open": chunks})).await;
    let (mut socket, _) = s.connect("/long").await;
    message(&mut socket).await;
    socket.close(None).await.unwrap();

    let mut received = 1;
    while let Some(Ok(message)) = next(&mut socket).await {
        received += usize::from(message.is_text());
    }
    assert!(received < 10_000, "the whole script went out before the close was read: {received}");
}

#[tokio::test]
async fn unmatched_messages_are_listed_on_their_own() {
    // [SRV-177]
    let s = server().await;
    s.stub("sock", "/u", json!({"kind": "websocket"})).await;
    s.register("", reply_stub("pong", "/u", "pong", json!({"bodyContains": ["ping"]}))).await;
    let (mut socket, id) = s.connect("/u").await;
    exchange(&mut socket, "ping").await;
    socket.send(Message::text("surprise")).await.unwrap();
    s.awaited_events(json!({"stream": id, "type": "received"}), 2).await;
    s.http.get(format!("{}/nowhere", s.url)).send().await.unwrap();

    let messages = s.get("/__mokksy/unmatched/messages").await;
    assert_eq!(messages.as_array().unwrap().len(), 1, "{messages}");
    assert_eq!(messages[0]["bodyText"], "surprise");
    assert_eq!(s.get("/__mokksy/unmatched/messages?stub=pong").await, messages);
    assert_eq!(s.get("/__mokksy/unmatched/messages?stub=sock").await, json!([]));
    assert_eq!(s.get("/__mokksy/unmatched").await[0]["path"], "/nowhere");
}

#[tokio::test]
async fn replies_without_steps_count_as_pending_until_the_writer_takes_them() {
    // [SRV-174]
    let s = server().await;
    let ack = json!({"kind": "websocketMessage", "steps": []});
    for (path, delay_ms) in [("/idle", 0), ("/busy", 60_000)] {
        let open = json!([{"action": "send", "data": "ready", "delayMs": delay_ms}]);
        s.stub(&path[1..], path, json!({"kind": "websocket", "open": open})).await;
        s.register("", json!({"path": path, "reply": ack})).await;
    }

    let (mut idle, id) = s.connect("/idle").await;
    message(&mut idle).await;
    for _ in 0..200 {
        idle.send(Message::text("x")).await.unwrap();
    }
    s.awaited_events(json!({"stream": id, "type": "received"}), 200).await;
    assert_eq!(s.command(&id, json!({"action": "send", "data": "still open"})).await, 204);
    assert_eq!(message(&mut idle).await, Message::text("still open"));

    let (mut busy, _) = s.connect("/busy").await;
    for _ in 0..40 {
        busy.send(Message::text("x")).await.unwrap();
    }
    assert_eq!(closed_with(&mut busy).await, (1008, "too many pending replies".into()));
}

#[tokio::test]
async fn a_close_says_whether_the_connection_was_aborted_and_socket_events_share_the_exchange() {
    // [SRV-178, SRV-182]
    let s = server().await;
    s.stub("by-server", "/s", json!({"kind": "websocket", "open": [{"action": "close"}]})).await;
    s.stub("dropped", "/d", json!({"kind": "websocket", "open": [{"action": "abort"}]})).await;

    for (path, aborted) in [("/s", false), ("/d", true)] {
        let (mut socket, id) = s.connect(path).await;
        next(&mut socket).await;
        let close = s.awaited_events(json!({"stream": id, "type": "close"}), 1).await;
        assert_eq!(close[0]["aborted"], aborted, "{path}");
        let handshake = s.events(json!({"path": path, "type": "request"})).await;
        for event in s.events(json!({"stream": id})).await {
            assert_eq!(event["exchange"], handshake[0]["seq"], "{event}");
        }
    }
}
