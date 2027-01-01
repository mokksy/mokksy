//! What a mock request got back, as the journal records it: `response`, `chunk` and `close`.
mod common;

use common::serve;
use serde_json::{json, Value};
use std::time::Duration;
use tokio::time::{sleep, timeout};

struct Server {
    url: String,
    http: reqwest::Client,
}

async fn server() -> Server {
    Server { url: serve(mokksy::app()).await, http: reqwest::Client::new() }
}

impl Server {
    async fn stub(&self, stub: Value) {
        let response = self.http.post(format!("{}/__mokksy/stubs", self.url)).json(&stub).send().await.unwrap();
        assert_eq!(response.status(), 201, "{}", response.text().await.unwrap());
    }

    async fn get(&self, path: &str) -> reqwest::Response {
        self.http.get(format!("{}{path}", self.url)).send().await.unwrap()
    }

    async fn events(&self, query: Value) -> Vec<Value> {
        let response = self.http.post(format!("{}/__mokksy/events/query", self.url)).json(&query).send().await.unwrap();
        assert_eq!(response.status(), 200);
        response.json().await.unwrap()
    }

    /// The first `count` events that meet the query, once there are that many.
    async fn awaited(&self, query: Value, count: usize) -> Vec<Value> {
        let wait = async {
            loop {
                let found = self.events(query.clone()).await;
                if found.len() >= count {
                    return found;
                }
                sleep(Duration::from_millis(10)).await;
            }
        };
        timeout(Duration::from_secs(5), wait).await.expect("events")
    }
}

fn types(events: &[Value]) -> Vec<&str> {
    events.iter().map(|e| e["type"].as_str().unwrap()).collect()
}

#[tokio::test]
async fn every_reply_is_recorded_with_its_status_in_the_exchange_of_its_request() {
    // [SRV-178, SRV-180, SRV-184]
    let s = server().await;
    s.stub(json!({"id": "a", "path": "/a", "reply": {"kind": "raw", "status": 201, "body": "secret"}})).await;
    s.stub(json!({"id": "w", "path": "/w", "reply": {"kind": "websocket"}})).await;

    for (path, status, stub) in [("/a", 201, json!("a")), ("/none", 404, Value::Null), ("/w", 426, json!("w"))] {
        assert_eq!(s.get(path).await.status(), status);
        let events = s.events(json!({"path": path})).await;

        assert_eq!(types(&events), ["request", "response"], "{path}");
        let response = &events[1];
        assert_eq!(response["status"], status);
        assert_eq!(response["matchedStub"], stub);
        assert_eq!(response["exchange"], events[0]["seq"]);
        assert_eq!((&response["bodyDropped"], &response["body"]), (&json!("notRecorded"), &Value::Null));
        assert_eq!(s.events(json!({"status": status, "path": path})).await, events[1..]);
        assert_eq!(s.events(json!({"exchange": events[0]["seq"]})).await, events);
    }
}

#[tokio::test]
async fn a_stub_that_records_replies_keeps_the_body_and_each_frame() {
    // [SRV-181, SRV-184]
    let s = server().await;
    s.stub(json!({"path": "/b", "recordResponse": true, "reply": {"kind": "raw", "body": {"ok": true}}})).await;
    s.stub(json!({"path": "/s", "recordResponse": true, "reply": {"kind": "sse", "steps": [
        {"action": "send", "data": "a\nb", "event": "delta"}, {"action": "send", "data": {"n": 2}}]}}))
        .await;

    s.get("/b").await.text().await.unwrap();
    s.get("/s").await.text().await.unwrap();

    let body = s.events(json!({"path": "/b", "type": "response", "match": [{"path": "/ok", "equals": true}]})).await;
    assert_eq!(body.len(), 1);
    // the client has read to the end, so the events are there without waiting
    let events = s.events(json!({"path": "/s"})).await;
    assert_eq!(types(&events), ["request", "response", "chunk", "chunk", "close"]);
    assert_eq!((&events[2]["bodyText"], &events[2]["event"]), (&json!("a\nb"), &json!("delta")));
    assert_eq!(events[3]["body"], json!({"n": 2}));
    assert_eq!(events[4]["aborted"], false);
    for event in &events[1..] {
        assert_eq!(event["stream"], events[1]["stream"], "{event}");
        assert_eq!(event["exchange"], events[0]["seq"], "{event}");
    }
}

#[tokio::test]
async fn a_comment_is_not_journaled_and_raw_bytes_are_a_chunk_without_an_event_name() {
    // [SRV-189, SRV-190, SRV-181]
    let s = server().await;
    s.stub(json!({"path": "/s", "recordResponse": true, "reply": {"kind": "sse", "steps": [
        {"action": "comment", "data": "keep-alive"},
        {"action": "send", "data": "a", "event": "delta"},
        {"action": "raw", "data": "data: cut"}]}}))
        .await;

    s.get("/s").await.text().await.unwrap();

    let events = s.events(json!({"path": "/s"})).await;
    assert_eq!(types(&events), ["request", "response", "chunk", "chunk", "close"]);
    assert_eq!((&events[2]["bodyText"], &events[2]["event"]), (&json!("a"), &json!("delta")));
    assert_eq!((&events[3]["bodyText"], &events[3]["event"]), (&json!("data: cut"), &Value::Null));
}

#[tokio::test]
async fn a_close_says_whether_the_stream_was_aborted() {
    // [SRV-181]
    let s = server().await;
    let step = json!({"action": "send", "data": "x"});
    s.stub(json!({"path": "/ab", "reply": {"kind": "stream", "steps": [step, {"action": "abort"}]}})).await;
    s.stub(json!({"path": "/gone", "reply": {"kind": "stream", "chunkDelayMs": 60_000, "steps": [step, step]}})).await;
    s.stub(json!({"path": "/short", "reply": {"kind": "stream", "framing": "raw",
        "headers": {"content-length": "9"}, "steps": [{"action": "send", "data": "abc"}]}}))
        .await;
    let length = json!({"content-length": "9"});
    s.stub(json!({"path": "/cut", "reply": {"kind": "stream", "framing": "raw", "headers": length,
        "steps": [{"action": "send", "data": "123456789"}]}}))
        .await;

    assert!(s.get("/ab").await.text().await.is_err());
    let mut gone = s.get("/gone").await;
    gone.chunk().await.unwrap();
    drop(gone);
    assert_eq!(s.get("/cut").await.text().await.unwrap(), "123456789");
    assert!(s.get("/short").await.text().await.is_err());

    for (path, aborted) in [("/ab", true), ("/gone", true), ("/cut", false), ("/short", true)] {
        let close = s.awaited(json!({"path": path, "type": "close"}), 1).await;
        assert_eq!(close[0]["aborted"], aborted, "{path}");
    }
}

#[tokio::test]
async fn a_reply_without_a_body_has_no_stream() {
    // [SRV-181]
    let s = server().await;
    s.stub(json!({"path": "/n", "reply": {"kind": "stream", "status": 204, "steps": []}})).await;

    s.get("/n").await;

    let events = s.events(json!({"path": "/n"})).await;
    assert_eq!(types(&events), ["request", "response"]);
    assert_eq!(events[1]["stream"], Value::Null);
}

#[tokio::test]
async fn a_reply_to_a_request_from_before_a_reset_is_not_recorded() {
    // [SRV-183]
    let s = server().await;
    let admin = format!("{}/__mokksy", s.url);
    s.stub(json!({"path": "/slow", "reply": {"kind": "raw", "delayMs": 300}})).await;
    let slow = tokio::spawn(s.http.get(format!("{}/__scope/one/slow", s.url)).send());
    s.awaited(json!({"type": "request"}), 1).await;

    s.http.post(format!("{admin}/reset?scope=one")).send().await.unwrap();
    s.stub(json!({"path": "/slow", "reply": {"kind": "raw"}})).await;
    s.get("/__scope/two/slow").await;
    slow.await.unwrap().unwrap();

    let events = s.events(json!({})).await;
    assert_eq!(types(&events), ["request", "response"], "only the other scope: {events:?}");
}

#[tokio::test]
async fn status_is_refused_for_a_type_that_has_none() {
    // [SRV-161]
    let s = server().await;
    for query in [json!({"type": "request", "status": 200}), json!({"status": -1}), json!({"exchange": -1})] {
        let url = format!("{}/__mokksy/events/query", s.url);
        let response = s.http.post(url).json(&query).send().await.unwrap();
        assert_eq!(response.status(), 400, "{query}");
    }
}

#[tokio::test]
async fn a_reset_of_the_server_stops_a_stream_in_progress_from_recording() {
    // [SRV-183]
    let s = server().await;
    let steps = json!([{"action": "send", "data": "a"}, {"action": "send", "data": "b", "delayMs": 200}]);
    s.stub(json!({"path": "/s", "recordResponse": true, "reply": {"kind": "stream", "steps": steps}})).await;
    let reply = s.get("/s").await;
    s.awaited(json!({"type": "chunk"}), 1).await;

    s.http.post(format!("{}/__mokksy/reset", s.url)).send().await.unwrap();
    reply.bytes().await.unwrap();

    assert_eq!(s.events(json!({})).await, Vec::<Value>::new());
}

#[tokio::test]
async fn a_head_reply_has_no_body_to_keep_and_a_stub_can_refuse_to_keep_one() {
    // [SRV-181, SRV-184]
    let s = server().await;
    s.stub(json!({"path": "/h", "recordResponse": true, "reply": {"kind": "raw", "body": "never sent"}})).await;

    s.http.head(format!("{}/h", s.url)).send().await.unwrap();

    let response = s.awaited(json!({"type": "response"}), 1).await.remove(0);
    assert_eq!((&response["body"], &response["bodyDropped"]), (&Value::Null, &Value::Null));
}

#[tokio::test]
async fn an_id_named_only_by_a_late_reply_can_be_used_again() {
    // [SRV-22]
    let s = server().await;
    let admin = format!("{}/__mokksy", s.url);
    let stub = json!({"id": "slow", "path": "/slow", "reply": {"kind": "raw", "delayMs": 300}});
    s.stub(stub.clone()).await;
    let slow = tokio::spawn(s.http.get(format!("{}/slow", s.url)).send());
    s.awaited(json!({"type": "request"}), 1).await;

    s.http.delete(format!("{admin}/stubs/slow")).send().await.unwrap();
    s.http.delete(format!("{admin}/requests")).send().await.unwrap();
    slow.await.unwrap().unwrap();

    s.stub(stub).await;
}
