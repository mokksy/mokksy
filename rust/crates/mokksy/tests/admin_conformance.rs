//! Drives the real server through the client generated from `mokksy-client/openapi.yaml`.
//! If the server drifts from the spec, these calls fail to decode or return the wrong status.
mod common;

use common::{client, serve};
use mokksy_client::{types, Client, ClientInfo};
use serde_json::json;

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
    // [SRV-20, SRV-92]
    let c = client().await;

    c.health().await.unwrap();

    let id = c.add_stub(None, None, &stub("/a")).await.unwrap().into_inner().id;
    c.remove_stub(&id, None, None).await.unwrap();
    assert_eq!(c.remove_stub(&id, None, None).await.unwrap_err().status().unwrap(), 404);

    c.add_stub(None, None, &stub("/b")).await.unwrap();
    c.clear_stubs(None, None).await.unwrap();
}

#[tokio::test]
async fn invalid_respond_is_a_documented_400() {
    // [SRV-24, SRV-25]
    let c = client().await;
    let mut bad = stub("/c");
    bad.respond.kind = "no-such-encoder".into();

    match c.add_stub(None, None, &bad).await.unwrap_err() {
        mokksy_client::Error::ErrorResponse(r) => {
            assert_eq!(r.status(), 400);
            assert!(r.error.contains("no-such-encoder"));
        }
        other => panic!("expected the documented 400 Error body, got {other:?}"),
    }
}

#[tokio::test]
async fn journal_and_reset_match_the_spec() {
    // [SRV-95, SRV-97, SRV-98]
    let c = client().await;
    c.add_stub(None, None, &stub("/hit")).await.unwrap();
    let base = c.baseurl().to_string();
    let http = reqwest::Client::new();
    http.post(format!("{base}/hit")).json(&json!({"model": "m"})).send().await.unwrap();
    http.post(format!("{base}/miss")).json(&json!({})).send().await.unwrap();

    let all = c.list_requests(None, None, None).await.unwrap().into_inner();
    assert_eq!(all.len(), 2);
    assert!(all.iter().any(|e| e.path == "/hit" && e.matched_stub.is_some()));
    let unmatched = c.list_unmatched(None, None, None).await.unwrap().into_inner();
    assert_eq!(unmatched.len(), 1);
    assert_eq!(unmatched[0].path, "/miss");

    c.reset(None, None).await.unwrap();
    assert!(c.list_requests(None, None, None).await.unwrap().into_inner().is_empty());
}

#[tokio::test]
async fn encoder_specific_respond_fields_survive_the_spec_types() {
    let c = client().await;
    let mut s = stub("/extras");
    s.respond.extra.insert("body".into(), json!("payload"));
    c.add_stub(None, None, &s).await.unwrap();

    let reply = reqwest::Client::new()
        .post(format!("{}/extras", c.baseurl()))
        .json(&json!({"model": "m"}))
        .send()
        .await
        .unwrap();
    assert_eq!(reply.text().await.unwrap(), "payload");
}

#[tokio::test]
async fn stubs_that_would_misbehave_are_rejected() {
    // [SRV-24, SRV-26, SRV-27, SRV-28, SRV-29]
    let url = serve(mokksy::app()).await;
    let raw = json!({"kind": "raw"});
    let bad = [
        json!({"path": "/a", "respond": raw, "match": [{"path": "/m", "equal": "typo"}]}),
        json!({"path": "/a", "respond": raw, "match": [{"path": "/m", "equals": null}]}),
        json!({"path": "/a", "respond": raw, "match": [{"path": "m", "equals": 1}]}),
        json!({"path": "/a", "respond": raw, "match": [{"path": "foo:x", "equals": 1}]}),
        json!({"path": "/a", "respond": raw, "match": [{"path": "header:", "equals": "1"}]}),
        json!({"path": "/a", "respond": raw, "match": [{"path": "header:x", "matches": "("}]}),
        json!({"path": "/a", "respond": raw, "onse": true}),
        json!({"path": "/a", "respond": {"kind": "raw", "status": 1000}}),
        json!({"path": "/a", "respond": {"kind": "raw", "status": 65736}}),
        json!({"path": "/a", "respond": {"kind": "raw", "status": 101}}),
        json!({"path": "/a", "respond": {"kind": "raw", "contentType": "a\nb"}}),
        json!({"path": "/a", "respond": {"kind": "raw", "delayMs": "5"}}),
        json!({"path": "/a", "respond": {"kind": "raw", "delayMs": -1}}),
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
    // [SRV-96]
    let url = serve(mokksy::app_with_limit(mokksy::default_registry(), 1024)).await;
    let reply = reqwest::Client::new().post(format!("{url}/big")).body("x".repeat(2048)).send().await.unwrap();
    assert_eq!(reply.status(), 413);

    let unmatched = Client::new(&url).list_unmatched(None, None, None).await.unwrap().into_inner();
    assert_eq!(unmatched.len(), 1);
    assert_eq!(unmatched[0].path, "/big");
    assert!(unmatched[0].closest_stub.is_none());
}

#[tokio::test]
async fn a_raised_limit_accepts_big_requests_and_big_stubs() {
    let url = serve(mokksy::app_with_limit(mokksy::default_registry(), 8 * 1024 * 1024)).await;
    let big = "x".repeat(3 * 1024 * 1024);
    let stub = json!({"path": "/big", "respond": {"kind": "raw", "body": big}});
    let http = reqwest::Client::new();
    assert_eq!(http.post(format!("{url}/__mokksy/stubs")).json(&stub).send().await.unwrap().status(), 201);
    assert_eq!(http.post(format!("{url}/big")).body(big).send().await.unwrap().status(), 200);
}

#[tokio::test]
async fn kinds_list_the_fields_each_kind_reads() {
    // [SRV-132]
    let kinds = client().await.list_kinds().await.unwrap().into_inner();
    let names: Vec<_> = kinds.iter().map(|k| k.kind.as_str()).collect();
    assert!(names.windows(2).all(|w| w[0] < w[1]), "sorted: {names:?}");
    assert!(names.contains(&"openai.chat"));

    let raw = kinds.iter().find(|k| k.kind == "raw").unwrap();
    assert!(raw.checked);
    let type_of = |n: &str| raw.fields.iter().find(|f| f.name == n).map(|f| f.type_.clone());
    assert_eq!(type_of("status").as_deref(), Some("integer"));
    assert_eq!(type_of("body").as_deref(), Some("any"));
    assert_eq!(type_of("contentType").as_deref(), Some("string"));
    assert_eq!(type_of("delayMs").as_deref(), Some("integer"));
    assert_eq!(type_of("headers").as_deref(), Some("object"));
}

#[tokio::test]
async fn kinds_mark_deprecated_aliases() {
    // [SRV-132]
    let kinds = client().await.list_kinds().await.unwrap().into_inner();
    let anthropic = kinds.iter().find(|k| k.kind == "anthropic.messages").unwrap();
    let field = |n: &str| anthropic.fields.iter().find(|f| f.name == n).unwrap();
    assert_eq!((field("stopReason").type_.as_str(), field("stopReason").deprecated), ("string", Some(true)));
    assert_eq!(field("stopReason").alias_of.as_deref(), Some("finishReason"));
    assert_eq!((field("finishReason").deprecated, field("finishReason").alias_of.clone()), (None, None));
}

#[tokio::test]
async fn unchecked_kind_lists_only_common_fields() {
    // [SRV-132]
    let mut registry = mokksy::default_registry();
    registry.add("custom.any", |_, _, _| Ok(mokksy_core::plan::Plan::sse(vec![])));
    let c = Client::new(&serve(mokksy::app_with(registry)).await);

    let kinds = c.list_kinds().await.unwrap().into_inner();
    let custom = kinds.iter().find(|k| k.kind == "custom.any").unwrap();
    assert!(!custom.checked);
    let names: Vec<_> = custom.fields.iter().map(|f| f.name.as_str()).collect();
    assert_eq!(names, ["delayMs", "chunkDelayMs", "headers"]);
}

#[tokio::test]
async fn journal_combines_repeated_headers_and_stamps_receive_time() {
    // [SRV-96, SRV-136]
    let c = client().await;
    c.add_stub(None, None, &stub("/tagged")).await.unwrap();
    let now = || std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).unwrap().as_millis() as i64;
    reqwest::Client::new()
        .post(format!("{}/tagged", c.baseurl()))
        .header("x-tag", "a")
        .header("x-tag", "b")
        .json(&json!({"model": "m"}))
        .send()
        .await
        .unwrap();

    let all = c.list_requests(None, None, None).await.unwrap().into_inner();
    let e = all.iter().find(|e| e.path == "/tagged").unwrap();
    assert_eq!(e.headers["x-tag"], "a, b");
    assert!(now() - e.received_at_ms < 60_000);
}

#[tokio::test]
async fn one_stub_is_served_with_its_match_count_within_its_scope() {
    // [SRV-142]
    let c = client().await;
    let id = c.add_stub(Some("s1"), None, &stub("/hit")).await.unwrap().into_inner().id;
    let http = reqwest::Client::new();
    http.post(format!("{}/__scope/s1/hit", c.baseurl())).json(&json!({"model": "m"})).send().await.unwrap();

    let info = c.get_stub(&id, Some("s1"), None).await.unwrap().into_inner();
    assert_eq!((info.id.as_str(), info.match_count), (id.as_str(), 1));
    assert_eq!(c.get_stub(&id, None, None).await.unwrap().into_inner().path, "/hit");
    assert_eq!(c.get_stub(&id, Some("s2"), None).await.unwrap_err().status().unwrap(), 404);
    assert_eq!(c.get_stub(&id, None, Some(true)).await.unwrap_err().status().unwrap(), 404);
    assert_eq!(c.get_stub("nope", None, None).await.unwrap_err().status().unwrap(), 404);
}

#[tokio::test]
async fn an_unmatched_request_journals_its_closest_stub() {
    // [SRV-96, SRV-143]
    let c = client().await;
    let id = c.add_stub(None, None, &stub("/a")).await.unwrap().into_inner().id;
    reqwest::Client::new().post(format!("{}/a", c.baseurl())).json(&json!({"model": "x"})).send().await.unwrap();
    reqwest::Client::new().get(format!("{}/other", c.baseurl())).send().await.unwrap();

    let all = c.list_requests(None, None, None).await.unwrap().into_inner();
    let closest = all[0].closest_stub.as_ref().unwrap();
    assert_eq!(closest.id, id);
    assert!(!closest.failed.is_empty());
    assert!(all[1].closest_stub.is_none(), "no stub met a condition");
}

#[tokio::test]
async fn unmatched_can_be_narrowed_to_the_closest_stub() {
    // [SRV-98, SRV-143]
    let c = client().await;
    let a = c.add_stub(None, None, &stub("/a")).await.unwrap().into_inner().id;
    let b = c.add_stub(None, None, &stub("/b")).await.unwrap().into_inner().id;
    let http = reqwest::Client::new();
    for path in ["/a", "/b", "/b"] {
        http.post(format!("{}{path}", c.baseurl())).json(&json!({"model": "x"})).send().await.unwrap();
    }
    async fn paths(c: &Client, id: &str) -> Vec<String> {
        let got = c.list_unmatched(None, Some(id), None).await.unwrap().into_inner();
        got.into_iter().map(|e| e.path).collect()
    }
    assert_eq!(paths(&c, &a).await, ["/a"]);
    assert_eq!(paths(&c, &b).await, ["/b", "/b"]);
    assert!(paths(&c, "nope").await.is_empty());
    assert_eq!(c.list_unmatched(None, None, None).await.unwrap().into_inner().len(), 3);
}

#[tokio::test]
async fn a_consumed_once_stub_is_gone_but_its_matches_are_still_counted() {
    // [SRV-97, SRV-142]
    let c = client().await;
    let mut once = serde_json::to_value(stub("/once")).unwrap();
    once["once"] = json!(true);
    let id = c.add_stub(None, None, &serde_json::from_value(once).unwrap()).await.unwrap().into_inner().id;
    let reply = reqwest::Client::new().post(format!("{}/once", c.baseurl())).json(&json!({"model": "m"}));
    assert_eq!(reply.send().await.unwrap().status(), 200);

    assert_eq!(c.get_stub(&id, None, None).await.unwrap_err().status().unwrap(), 404);
    let counted = c.list_requests(None, Some(&id), None).await.unwrap();
    assert_eq!(counted.headers().get("x-mokksy-count").unwrap(), "1");
}

#[tokio::test]
async fn the_404_body_and_the_journal_name_the_same_closest_stub() {
    // [SRV-143]
    let c = client().await;
    c.add_stub(None, None, &stub("/a")).await.unwrap();
    let miss = reqwest::Client::new().post(format!("{}/a", c.baseurl())).json(&json!({"model": "x"}));
    let body: serde_json::Value = miss.send().await.unwrap().json().await.unwrap();
    let journaled = c.list_unmatched(None, None, None).await.unwrap().into_inner();
    let closest = journaled[0].closest_stub.as_ref().unwrap();
    assert_eq!(body["closestStub"]["id"], closest.id.as_str());
    assert_eq!(body["closestStub"]["failed"], json!(closest.failed));
}

#[tokio::test]
async fn a_scoped_miss_is_attributed_to_an_unscoped_closest_stub() {
    // [SRV-143]
    let c = client().await;
    let id = c.add_stub(None, None, &stub("/a")).await.unwrap().into_inner().id;
    let miss = reqwest::Client::new().post(format!("{}/__scope/s1/a", c.baseurl())).json(&json!({"model": "x"}));
    miss.send().await.unwrap();
    let found = c.list_unmatched(None, Some(&id), None).await.unwrap().into_inner();
    assert_eq!(found.len(), 1);
    assert_eq!(found[0].scope.as_deref(), Some("s1"));
}
