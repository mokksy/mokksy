//! Drives the real server through the client generated from `mokksy-client/openapi.yaml`.
//! If the server drifts from the spec, these calls fail to decode or return the wrong status.
use mokksy_client::{types, Client, ClientInfo};
use serde_json::json;

async fn client() -> Client {
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let url = format!("http://{}", listener.local_addr().unwrap());
    tokio::spawn(async move { axum::serve(listener, mokksy::app()).await.unwrap() });
    Client::new(&url)
}

fn stub(path: &str) -> types::Stub {
    serde_json::from_value(json!({
        "path": path, "method": "POST",
        "match": [{"path": "/model", "equals": "m"}],
        "respond": {"kind": "raw", "status": 200, "body": "hi"}
    }))
    .unwrap()
}

#[tokio::test]
async fn stub_lifecycle_matches_the_spec() {
    let c = client().await;

    c.health().await.unwrap();

    let id = c.add_stub(None, &stub("/a")).await.unwrap().into_inner().id;
    c.remove_stub(&id, None).await.unwrap();
    assert_eq!(c.remove_stub(&id, None).await.unwrap_err().status().unwrap(), 404);

    c.add_stub(None, &stub("/b")).await.unwrap();
    c.clear_stubs(None).await.unwrap();
}

#[tokio::test]
async fn invalid_respond_is_a_documented_400() {
    let c = client().await;
    let mut bad = stub("/c");
    bad.respond.kind = "no-such-encoder".into();

    match c.add_stub(None, &bad).await.unwrap_err() {
        mokksy_client::Error::ErrorResponse(r) => {
            assert_eq!(r.status(), 400);
            assert!(r.error.contains("no-such-encoder"));
        }
        other => panic!("expected the documented 400 Error body, got {other:?}"),
    }
}

#[tokio::test]
async fn journal_and_reset_match_the_spec() {
    let c = client().await;
    c.add_stub(None, &stub("/hit")).await.unwrap();
    let base = c.baseurl().to_string();
    let http = reqwest::Client::new();
    http.post(format!("{base}/hit")).json(&json!({"model": "m"})).send().await.unwrap();
    http.post(format!("{base}/miss")).json(&json!({})).send().await.unwrap();

    let all = c.list_requests(None, None).await.unwrap().into_inner();
    assert_eq!(all.len(), 2);
    assert!(all.iter().any(|e| e.path == "/hit" && e.matched_stub.is_some()));
    let unmatched = c.list_unmatched(None).await.unwrap().into_inner();
    assert_eq!(unmatched.len(), 1);
    assert_eq!(unmatched[0].path, "/miss");

    c.reset(None).await.unwrap();
    assert!(c.list_requests(None, None).await.unwrap().into_inner().is_empty());
}

#[tokio::test]
async fn encoder_specific_respond_fields_survive_the_spec_types() {
    let c = client().await;
    let mut s = stub("/extras");
    s.respond.extra.insert("body".into(), json!("payload"));
    c.add_stub(None, &s).await.unwrap();

    let reply = reqwest::Client::new()
        .post(format!("{}/extras", c.baseurl()))
        .json(&json!({"model": "m"}))
        .send()
        .await
        .unwrap();
    assert_eq!(reply.text().await.unwrap(), "payload");
}

async fn base_url(app: axum::Router) -> String {
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let url = format!("http://{}", listener.local_addr().unwrap());
    tokio::spawn(async move { axum::serve(listener, app).await.unwrap() });
    url
}

#[tokio::test]
async fn stubs_that_would_misbehave_are_rejected() {
    let url = base_url(mokksy::app()).await;
    let raw = json!({"kind": "raw"});
    let bad = [
        json!({"path": "/a", "respond": raw, "match": [{"path": "/m", "equal": "typo"}]}),
        json!({"path": "/a", "respond": raw, "match": [{"path": "/m", "equals": null}]}),
        json!({"path": "/a", "respond": raw, "match": [{"path": "m", "equals": 1}]}),
        json!({"path": "/a", "respond": raw, "onse": true}),
        json!({"path": "/a", "respond": {"kind": "raw", "status": 1000}}),
        json!({"path": "/a", "respond": {"kind": "raw", "status": 65736}}),
        json!({"path": "/a", "respond": {"kind": "raw", "contentType": "a\nb"}}),
        json!({"path": "/a", "respond": {"kind": "openai.chat.stream", "chunk": ["typo"]}}),
    ];
    for stub in bad {
        let reply = reqwest::Client::new().post(format!("{url}/__mokksy/stubs")).json(&stub).send().await.unwrap();
        assert_eq!(reply.status(), 400, "{stub}");
        let body: serde_json::Value = reply.json().await.expect("the documented Error body");
        assert!(body["error"].is_string(), "{body}");
    }
}

#[tokio::test]
async fn oversized_request_is_a_413_and_is_journaled_as_unmatched() {
    let url = base_url(mokksy::app_with_limit(mokksy::default_registry(), 1024)).await;
    let reply = reqwest::Client::new().post(format!("{url}/big")).body("x".repeat(2048)).send().await.unwrap();
    assert_eq!(reply.status(), 413);

    let unmatched = Client::new(&url).list_unmatched(None).await.unwrap().into_inner();
    assert_eq!(unmatched.len(), 1);
    assert_eq!(unmatched[0].path, "/big");
}

#[tokio::test]
async fn a_raised_limit_accepts_big_requests_and_big_stubs() {
    let url = base_url(mokksy::app_with_limit(mokksy::default_registry(), 8 * 1024 * 1024)).await;
    let big = "x".repeat(3 * 1024 * 1024);
    let stub = json!({"path": "/big", "respond": {"kind": "raw", "body": big}});
    let http = reqwest::Client::new();
    assert_eq!(http.post(format!("{url}/__mokksy/stubs")).json(&stub).send().await.unwrap().status(), 201);
    assert_eq!(http.post(format!("{url}/big")).body(big).send().await.unwrap().status(), 200);
}
