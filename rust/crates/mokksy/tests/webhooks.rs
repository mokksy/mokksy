//! Webhooks: the `then` steps of a stub, and the events they record.
mod common;

use common::serve;
use reqwest::{Client, Method};
use serde_json::{json, Value};
use std::time::Duration;

async fn server() -> String {
    serve(mokksy::app()).await
}

async fn register(url: &str, stub: Value) -> (u16, Value) {
    let response = Client::new().post(format!("{url}/__mokksy/stubs")).json(&stub).send().await.unwrap();
    (response.status().as_u16(), response.json().await.unwrap())
}

/// Registers a stub on `/pay` that sends the webhooks of `then`.
async fn pay_stub(url: &str, then: &[Value]) {
    let (status, reply) = register(url, json!({"path": "/pay", "respond": {"kind": "raw"}, "then": then})).await;
    assert_eq!(status, 201, "{reply}");
}

fn webhook(url: String) -> Value {
    json!({"action": "webhook", "url": url})
}

async fn pay(url: &str) {
    Client::new().post(format!("{url}/pay")).send().await.unwrap();
}

async fn events(url: &str, query: Value) -> Vec<Value> {
    let response = Client::new().post(format!("{url}/__mokksy/events/query")).json(&query).send().await.unwrap();
    response.json().await.unwrap()
}

/// Waits until `count` events meet the query.
async fn await_events(url: &str, query: Value, count: usize) -> Vec<Value> {
    tokio::time::timeout(Duration::from_secs(5), async {
        loop {
            let found = events(url, query.clone()).await;
            if found.len() >= count {
                return found;
            }
            tokio::time::sleep(Duration::from_millis(10)).await;
        }
    })
    .await
    .expect("timed out waiting for events")
}

async fn get_json(url: String) -> Value {
    reqwest::get(url).await.unwrap().json().await.unwrap()
}

#[tokio::test]
async fn a_webhook_reaches_a_stub_and_records_both_events() {
    // [SRV-163, SRV-164, SRV-169, SRV-160, SRV-161]
    let url = server().await;
    register(&url, json!({"id": "hook", "path": "/hook", "respond": {"kind": "raw", "status": 202}})).await;
    let step = json!({"action": "webhook", "url": format!("{url}/__scope/one/hook?k=v"), "method": "PUT",
        "headers": {"X-Sig": "abc"}, "data": {"status": "paid"}});
    register(&url, json!({"id": "pay", "path": "/pay", "respond": {"kind": "raw"}, "then": [step]})).await;

    Client::new().post(format!("{url}/__scope/one/pay")).send().await.unwrap();
    await_events(&url, json!({"type": "webhookReply"}), 1).await;

    let mut all = events(&url, json!({})).await;
    all.retain(|e| e["type"] != "response");
    let kinds: Vec<_> = all.iter().map(|e| (e["type"].as_str().unwrap(), e["path"].as_str().unwrap())).collect();
    assert_eq!(kinds, [("request", "/pay"), ("webhook", "/hook"), ("request", "/hook"), ("webhookReply", "/hook")]);
    for event in [&all[1], &all[3]] {
        assert_eq!((&event["method"], &event["query"], &event["scope"]), (&json!("PUT"), &json!("k=v"), &json!("one")));
        assert_eq!(event["matchedStub"], "pay");
        assert_eq!(event["headers"]["x-sig"], "abc");
        assert_eq!(event["headers"]["content-type"], "application/json");
        assert_eq!(event["headers"]["host"], url.strip_prefix("http://").unwrap());
        assert_eq!(event["bodyText"], r#"{"status":"paid"}"#);
        assert_eq!(event["body"], json!({"status": "paid"}));
    }
    assert_eq!(all[3]["status"], 202);
    assert_eq!(all[1]["headers"], all[2]["headers"]);
    assert_eq!(all[2]["bodyText"], all[1]["bodyText"]);
    assert_eq!(events(&url, json!({"stub": "pay", "type": "webhook"})).await.len(), 1);
}

#[tokio::test]
async fn webhook_events_match_by_body_field_like_requests() {
    // [SRV-161, SRV-52, SRV-169]
    let url = server().await;
    let multipart = "--b\r\ncontent-disposition: form-data; name=\"status\"\r\n\r\npaid\r\n--b--\r\n";
    let then: Vec<_> = [
        ("application/json", json!({"status": "paid"})),
        ("application/x-www-form-urlencoded", json!("status=paid&n=1")),
        ("multipart/form-data; boundary=b", json!(multipart)),
    ]
    .into_iter()
    .map(|(kind, data)| {
        json!({"action": "webhook", "url": format!("{url}/hook"), "headers": {"content-type": kind}, "data": data})
    })
    .collect();
    pay_stub(&url, &then).await;

    pay(&url).await;
    await_events(&url, json!({"type": "webhookReply"}), 3).await;

    for kind in ["request", "webhook", "webhookReply"] {
        let paid = json!({"type": kind, "path": "/hook", "match": [{"path": "/status", "equals": "paid"}]});
        assert_eq!(events(&url, paid).await.len(), 3, "{kind}");
    }
}

#[tokio::test]
async fn the_payload_is_sent_as_given_and_post_is_the_default() {
    // [SRV-164]
    let url = server().await;
    let step = json!({"action": "webhook", "url": format!("{url}/hook"), "dataBase64": "/wD+",
        "headers": {"content-type": "application/x-raw"}, "data": null});
    pay_stub(&url, &[step]).await;

    pay(&url).await;

    let received = await_events(&url, json!({"type": "request", "path": "/hook"}), 1).await;
    assert_eq!(received[0]["method"], "POST");
    assert_eq!(received[0]["bodyBase64"], "/wD+");
    assert_eq!(received[0]["headers"]["content-type"], "application/x-raw");
}

#[tokio::test]
async fn a_webhook_waits_for_both_delays_even_if_the_client_left() {
    // [SRV-163]
    let url = server().await;
    let step = json!({"action": "webhook", "url": format!("{url}/hook"), "delayMs": 150});
    register(&url, json!({"path": "/pay", "respond": {"kind": "raw", "delayMs": 250}, "then": [step]})).await;

    let gone = Client::new().post(format!("{url}/pay")).timeout(Duration::from_millis(50)).send().await;
    assert!(gone.unwrap_err().is_timeout());

    let sent = await_events(&url, json!({"type": "webhook"}), 1).await;
    let request = events(&url, json!({"path": "/pay"})).await;
    let waited = sent[0]["timestampMs"].as_u64().unwrap() - request[0]["timestampMs"].as_u64().unwrap();
    assert!(waited >= 390, "{waited} ms");
}

#[tokio::test]
async fn webhook_events_are_not_requests() {
    // [SRV-160, SRV-91, SRV-96]
    let (url, sink) = (server().await, server().await);
    register(
        &url,
        json!({"id": "pay", "path": "/pay", "respond": {"kind": "raw"},
        "then": [webhook(format!("{sink}/hook"))]}),
    )
    .await;

    pay(&url).await;
    await_events(&url, json!({"type": "webhookReply"}), 1).await;

    for query in ["requests", "requests?stub=pay"] {
        let response = reqwest::get(format!("{url}/__mokksy/{query}")).await.unwrap();
        assert_eq!(response.headers()["x-mokksy-count"], "1", "{query}");
        assert_eq!(response.json::<Value>().await.unwrap().as_array().unwrap().len(), 1, "{query}");
    }
    assert_eq!(get_json(format!("{url}/__mokksy/unmatched")).await, json!([]));
    assert_eq!(get_json(format!("{url}/__mokksy/stubs/pay")).await["matchCount"], 1);
}

#[tokio::test]
async fn invalid_webhooks_are_refused_over_http_and_in_yaml() {
    // [SRV-166, SRV-24, SRV-13]
    let url = server().await;
    let local = "http://127.0.0.1:9/hook";
    for (step, expected) in [
        (webhook("https://127.0.0.1/hook".into()), "http"),
        (webhook("http://example.com/hook".into()), "MOKKSY_WEBHOOK_HOSTS"),
        (webhook("http://10.0.0.1/hook".into()), "MOKKSY_WEBHOOK_HOSTS"),
        (webhook("/hook".into()), "url"),
        (json!({"action": "webhook", "url": local, "urlFrom": "/a"}), "urlFrom"),
        (json!({"action": "webhook", "url": local, "data": 1, "dataBase64": "AA=="}), "mutually exclusive"),
        (json!({"action": "webhook", "url": local, "dataBase64": "!"}), "dataBase64"),
        (json!({"action": "webhook", "url": local, "method": "a b"}), "method"),
        (json!({"action": "webhook", "url": local, "headers": {"a b": "c"}}), "header"),
        (json!({"action": "webhook", "url": local, "headers": {"Content-Length": "1"}}), "content-length"),
        (json!({"action": "webhook", "url": local, "headers": {"transfer-encoding": "chunked"}}), "transfer-encoding"),
    ] {
        let stub = json!({"path": "/pay", "respond": {"kind": "raw"}, "then": [step]});
        let (status, reply) = register(&url, stub.clone()).await;
        assert_eq!(status, 400, "{step}");
        assert!(reply["error"].as_str().unwrap().contains(expected), "{step}: {reply}");
        let yaml = json!({"stubs": [stub]}).to_string();
        let loaded = mokksy::app_with_config(mokksy::default_registry(), mokksy::DEFAULT_MAX_BODY_BYTES, &yaml);
        assert!(loaded.unwrap_err().contains(expected), "{step}");
    }
    for allowed in ["http://localhost:9/", "http://[::1]:9/", "http://127.8.9.1/"] {
        pay_stub(&url, &[webhook(allowed.into())]).await;
    }
}

#[tokio::test]
async fn a_redirect_is_recorded_not_followed_and_a_refused_connection_is_an_error() {
    // [SRV-166, SRV-169]
    let (url, sink) = (server().await, server().await);
    let moved = json!({"kind": "raw", "status": 302, "headers": {"location": "/elsewhere"}});
    register(&sink, json!({"path": "/moved", "respond": moved})).await;
    let closed = std::net::TcpListener::bind("127.0.0.1:0").unwrap().local_addr().unwrap();
    let then = [webhook(format!("{sink}/moved")), webhook(format!("http://{closed}/none"))];
    pay_stub(&url, &then).await;

    pay(&url).await;

    let replies = await_events(&url, json!({"type": "webhookReply"}), 2).await;
    let reply = |path: &str| replies.iter().find(|e| e["path"] == path).unwrap();
    assert_eq!(reply("/moved")["status"], 302);
    assert!(reply("/none")["error"].is_string(), "{replies:?}");
    assert!(reply("/none").get("status").is_none());
    assert_eq!(events(&sink, json!({"type": "request"})).await.len(), 1);
}

#[tokio::test]
async fn removal_and_scope_reset_cancel_pending_webhooks() {
    // [SRV-167, SRV-103]
    let (url, sink) = (server().await, server().await);
    let later = |path: &str| json!({"action": "webhook", "url": format!("{sink}{path}"), "delayMs": 1000});
    let stub = |id: &str, once: bool| {
        json!({"id": id, "path": format!("/{id}"), "once": once, "respond": {"kind": "raw"},
            "then": [later(&format!("/{id}"))]})
    };
    for (id, once) in [("removed", false), ("once", true), ("shared", false)] {
        register(&url, stub(id, once)).await;
    }
    let http = Client::new();
    for path in ["/removed", "/once", "/__scope/a/shared", "/__scope/b/shared"] {
        http.post(format!("{url}{path}")).send().await.unwrap();
    }

    http.delete(format!("{url}/__mokksy/stubs/removed")).send().await.unwrap();
    http.post(format!("{url}/__mokksy/reset?scope=a")).send().await.unwrap();

    await_events(&sink, json!({"type": "request"}), 2).await;
    tokio::time::sleep(Duration::from_millis(300)).await;
    let mut received: Vec<_> =
        events(&sink, json!({"type": "request"})).await.iter().map(|e| e["path"].to_string()).collect();
    received.sort();
    assert_eq!(received, [r#""/once""#, r#""/shared""#]);
    let mut sent: Vec<_> = events(&url, json!({"type": "webhook"})).await.iter().map(|e| e["scope"].clone()).collect();
    sent.sort_by_key(Value::to_string);
    assert_eq!(sent, [json!("b"), Value::Null]);
}

#[tokio::test]
async fn clearing_stubs_and_resetting_the_stubs_scope_cancel_pending_webhooks() {
    // [SRV-167, SRV-103]
    let (cleared, reset, sink) = (server().await, server().await, server().await);
    let step = |path: &str| json!({"action": "webhook", "url": format!("{sink}{path}"), "delayMs": 1000});
    pay_stub(&cleared, &[step("/cleared")]).await;
    pay_stub(&reset, &[step("/reset")]).await;
    pay(&cleared).await;
    let http = Client::new();
    // the stub is shared, so only its own scope is unscoped, not the request's
    http.post(format!("{reset}/__scope/a/pay")).send().await.unwrap();

    http.delete(format!("{cleared}/__mokksy/stubs")).send().await.unwrap();
    http.post(format!("{reset}/__mokksy/reset?unscoped=true")).send().await.unwrap();

    tokio::time::sleep(Duration::from_millis(1500)).await;
    assert_eq!(events(&sink, json!({})).await, Vec::<Value>::new());
}

#[tokio::test]
async fn cancelling_a_started_webhook_records_its_reply_where_the_journal_is_kept() {
    // [SRV-167, SRV-169, SRV-95]
    // accepts connections, but never answers
    let hung = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
    let to_hung = |delay: u64| json!({"action": "webhook", "url": format!("http://{}/hook", hung.local_addr().unwrap()), "delayMs": delay});
    let http = Client::new();
    for (delay, trigger, cancel, expected) in [
        (0, "/pay", (Method::DELETE, "stubs/pay"), vec!["request", "webhook", "webhookReply"]),
        (0, "/pay", (Method::DELETE, "stubs"), vec!["request", "webhook", "webhookReply"]),
        (0, "/__scope/a/pay", (Method::POST, "reset?unscoped=true"), vec!["request", "webhook", "webhookReply"]),
        (0, "/__scope/a/pay", (Method::POST, "reset?scope=a"), vec![]),
        (600_000, "/pay", (Method::DELETE, "stubs/pay"), vec!["request"]),
    ] {
        let url = server().await;
        let stub = json!({"id": "pay", "path": "/pay", "respond": {"kind": "raw"}, "then": [to_hung(delay)]});
        register(&url, stub).await;
        http.post(format!("{url}{trigger}")).send().await.unwrap();
        let sent = if delay == 0 { "webhook" } else { "request" };
        await_events(&url, json!({"type": sent}), 1).await;

        http.request(cancel.0, format!("{url}/__mokksy/{}", cancel.1)).send().await.unwrap();

        let mut left = events(&url, json!({})).await;
        left.retain(|e| e["type"] != "response");
        let kinds: Vec<_> = left.iter().map(|e| e["type"].as_str().unwrap()).collect();
        assert_eq!(kinds, expected, "{trigger} {} {delay}", cancel.1);
        if let Some(reply) = left.iter().find(|e| e["type"] == "webhookReply") {
            assert_eq!((&reply["error"], &reply["matchedStub"]), (&json!("cancelled"), &json!("pay")));
            assert_eq!((&reply["path"], &reply["scope"]), (&left[1]["path"], &left[1]["scope"]));
        }
    }
}

#[tokio::test]
async fn a_late_reply_keeps_its_stub_id_taken() {
    // [SRV-22, SRV-94, SRV-167]
    let (url, sink) = (server().await, server().await);
    let step = json!({"action": "webhook", "url": format!("{sink}/hook"), "delayMs": 1000});
    let stub = json!({"id": "late", "path": "/pay", "once": true, "respond": {"kind": "raw"}, "then": [step]});
    register(&url, stub.clone()).await;
    pay(&url).await;
    Client::new().delete(format!("{url}/__mokksy/requests")).send().await.unwrap();

    assert_eq!(register(&url, stub.clone()).await.0, 201);
    let removed = Client::new().delete(format!("{url}/__mokksy/stubs/late")).send().await.unwrap();
    assert_eq!(removed.status(), 204);
    await_events(&url, json!({"type": "webhookReply"}), 1).await;

    assert_eq!(register(&url, stub.clone()).await.0, 400);
    Client::new().delete(format!("{url}/__mokksy/requests")).send().await.unwrap();
    assert_eq!(events(&url, json!({})).await, Vec::<Value>::new());
    assert_eq!(register(&url, stub).await.0, 201);
}

#[tokio::test]
async fn a_webhook_over_the_pending_limit_is_recorded_as_an_error() {
    // [SRV-168]
    let url = server().await;
    let step = json!({"action": "webhook", "url": format!("{url}/hook"), "delayMs": 600_000, "data": {"n": 1}});
    let then = vec![step; 1001];
    pay_stub(&url, &then).await;

    pay(&url).await;

    let replies = events(&url, json!({"type": "webhookReply"})).await;
    assert_eq!(replies.len(), 1);
    assert!(replies[0]["error"].as_str().unwrap().contains("1000"), "{replies:?}");
    assert_eq!(replies[0]["body"], json!({"n": 1}));
    Client::new().post(format!("{url}/__mokksy/reset")).send().await.unwrap();
}
