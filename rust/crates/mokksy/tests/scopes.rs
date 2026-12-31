//! Scopes share a server without seeing each other's stubs or requests.
mod common;

use common::serve;
use serde_json::{json, Value};

/// Registers a stub on `/x` that answers `body`; `query` is e.g. `?scope=a`. Returns its id.
async fn add(base: &str, query: &str, body: &str, extra: Value) -> String {
    let mut stub = json!({"path": "/x", "reply": {"kind": "raw", "body": body}});
    stub.as_object_mut().unwrap().extend(extra.as_object().cloned().unwrap_or_default());
    let url = format!("{base}/__mokksy/stubs{query}");
    let r = reqwest::Client::new().post(url).json(&stub).send().await.unwrap();
    assert_eq!(r.status(), 201);
    r.json::<Value>().await.unwrap()["id"].as_str().unwrap().to_string()
}

async fn text(url: String) -> String {
    reqwest::get(url).await.unwrap().text().await.unwrap()
}

async fn list(url: String) -> Vec<Value> {
    reqwest::get(url).await.unwrap().json().await.unwrap()
}

#[tokio::test]
async fn identical_stubs_in_two_scopes_do_not_collide() {
    // [SRV-100, SRV-101]
    let base = serve(mokksy::app()).await;
    add(&base, "?scope=a", "A", json!({"name": "same"})).await;
    add(&base, "?scope=b", "B", json!({"name": "same"})).await;

    assert_eq!(text(format!("{base}/__scope/a/x")).await, "A");
    assert_eq!(text(format!("{base}/__scope/b/x")).await, "B");
    assert_eq!(reqwest::get(format!("{base}/x")).await.unwrap().status(), 404, "scoped stubs are private");
}

#[tokio::test]
async fn a_scoped_stub_beats_a_more_specific_shared_one_and_shared_stubs_fill_in() {
    // [SRV-60, SRV-102]
    let base = serve(mokksy::app()).await;
    add(&base, "", "shared", json!({"method": "GET"})).await;

    assert_eq!(text(format!("{base}/__scope/a/x")).await, "shared");
    add(&base, "?scope=a", "own", json!({})).await;
    assert_eq!(text(format!("{base}/__scope/a/x")).await, "own");
}

#[tokio::test]
async fn journal_and_reset_are_limited_to_the_scope() {
    // [SRV-95, SRV-98, SRV-103]
    let base = serve(mokksy::app()).await;
    add(&base, "?scope=a", "A", json!({})).await;
    add(&base, "?scope=b", "B", json!({})).await;
    text(format!("{base}/__scope/a/x")).await;
    text(format!("{base}/__scope/b/typo")).await;

    assert!(list(format!("{base}/__mokksy/unmatched?scope=a")).await.is_empty());
    assert_eq!(list(format!("{base}/__mokksy/unmatched?scope=b")).await[0]["path"], "/typo");
    assert_eq!(list(format!("{base}/__mokksy/unmatched")).await.len(), 1, "no scope means everything");

    reqwest::Client::new().post(format!("{base}/__mokksy/reset?scope=b")).send().await.unwrap();
    assert!(list(format!("{base}/__mokksy/unmatched")).await.is_empty());
    assert_eq!(list(format!("{base}/__mokksy/stubs")).await.len(), 1);
    assert_eq!(list(format!("{base}/__mokksy/requests")).await.len(), 1);
}

#[tokio::test]
async fn live_streams_can_be_found_by_scope_and_path() {
    // [SRV-111]
    let base = serve(mokksy::app()).await;
    let mut stub = json!({"path": "/live", "reply": {"kind": "live"}});
    let url = format!("{base}/__mokksy/stubs?scope=a");
    reqwest::Client::new().post(url).json(&stub).send().await.unwrap();
    stub["path"] = json!("/other");
    let open = reqwest::get(format!("{base}/__scope/a/live")).await.unwrap();

    assert_eq!(list(format!("{base}/__mokksy/streams?scope=a&path=%2Flive")).await.len(), 1);
    assert!(list(format!("{base}/__mokksy/streams?scope=b")).await.is_empty());
    assert!(list(format!("{base}/__mokksy/streams?path=%2Fother")).await.is_empty());
    drop(open);
}

#[tokio::test]
async fn foreign_delete_is_ignored_and_a_matched_id_stays_reserved_until_history_is_cleared() {
    // [SRV-22, SRV-92]
    let base = serve(mokksy::app()).await;
    let client = reqwest::Client::new();
    for once in [false, true] {
        let id = add(&base, "?scope=a", "A", json!({"id":"same", "once":once})).await;
        let delete = format!("{base}/__mokksy/stubs/{id}");
        assert_eq!(client.delete(format!("{delete}?scope=b")).send().await.unwrap().status(), 404);
        assert_eq!(text(format!("{base}/__scope/a/x")).await, "A");
        if !once {
            assert_eq!(client.delete(format!("{delete}?scope=a")).send().await.unwrap().status(), 204);
        }
        for scope in ["a", "b"] {
            let stub = json!({"id":id, "path":"/x", "reply":{"kind":"raw","body":"B"}});
            assert_eq!(
                client.post(format!("{base}/__mokksy/stubs?scope={scope}")).json(&stub).send().await.unwrap().status(),
                400
            );
        }
        client.delete(format!("{base}/__mokksy/requests?scope=a")).send().await.unwrap().error_for_status().unwrap();
    }
}

#[tokio::test]
async fn another_scopes_stub_is_not_offered_as_the_closest_in_a_404() {
    // [SRV-65]
    let base = serve(mokksy::app()).await;
    let id = add(&base, "?scope=a", "A", json!({"method": "POST"})).await;
    let closest = |url: String| async move { list_one(url).await.get("closestStub").cloned() };

    assert_eq!(closest(format!("{base}/__scope/a/x")).await.unwrap()["id"], id.as_str());
    assert_eq!(closest(format!("{base}/__scope/b/x")).await, None);
    assert_eq!(closest(format!("{base}/x")).await, None);
}

async fn list_one(url: String) -> Value {
    reqwest::get(url).await.unwrap().json().await.unwrap()
}

#[tokio::test]
async fn an_empty_scope_id_is_rejected() {
    // [SRV-133, SRV-134]
    let base = serve(mokksy::app()).await;
    let r = reqwest::get(format!("{base}/__scope//x")).await.unwrap();
    assert_eq!(r.status(), 404);
    assert!(r.json::<Value>().await.unwrap()["error"].as_str().unwrap().contains("empty scope id"));
    assert!(list(format!("{base}/__mokksy/unmatched")).await.is_empty(), "not journaled");

    for url in [format!("{base}/__mokksy/stubs?scope="), format!("{base}/__mokksy/requests?scope=")] {
        let r = reqwest::get(url).await.unwrap();
        assert_eq!(r.status(), 400);
        assert_eq!(r.json::<Value>().await.unwrap()["error"], "scope must not be empty");
    }
}

#[tokio::test]
async fn a_mistyped_query_parameter_is_rejected_and_changes_nothing() {
    // [SRV-188]
    let base = serve(mokksy::app()).await;
    add(&base, "?scope=a", "A", json!({})).await;
    let http = reqwest::Client::new();
    let stub = json!({"path": "/y", "reply": {"kind": "raw"}});

    for request in [
        http.post(format!("{base}/__mokksy/reset?scop=b")),
        http.delete(format!("{base}/__mokksy/stubs?scop=b")),
        http.post(format!("{base}/__mokksy/stubs?scop=b")).json(&stub),
    ] {
        let r = request.send().await.unwrap();
        assert_eq!(r.status(), 400);
        assert!(r.json::<Value>().await.unwrap()["error"].as_str().unwrap().contains("unknown field `scop`"));
    }
    assert_eq!(list(format!("{base}/__mokksy/stubs")).await.len(), 1);
}

#[tokio::test]
async fn unscoped_reset_and_listing_leave_scoped_stubs_alone() {
    // [SRV-95, SRV-103]
    let base = serve(mokksy::app()).await;
    add(&base, "", "shared", json!({})).await;
    add(&base, "?scope=a", "A", json!({})).await;
    text(format!("{base}/x")).await;
    text(format!("{base}/__scope/a/x")).await;

    assert_eq!(list(format!("{base}/__mokksy/stubs")).await.len(), 2);
    assert_eq!(list(format!("{base}/__mokksy/stubs?unscoped=true")).await.len(), 1);
    assert_eq!(list(format!("{base}/__mokksy/requests?unscoped=true")).await.len(), 1);

    reqwest::Client::new().post(format!("{base}/__mokksy/reset?unscoped=true")).send().await.unwrap();
    assert_eq!(list(format!("{base}/__mokksy/stubs")).await.len(), 1);
    assert_eq!(list(format!("{base}/__mokksy/stubs?scope=a")).await.len(), 1);
    let requests = list(format!("{base}/__mokksy/requests")).await;
    assert_eq!(requests.len(), 1);
    assert_eq!(requests[0]["scope"], "a");
}

#[tokio::test]
async fn scope_combined_with_unscoped_is_rejected() {
    // [SRV-134]
    let base = serve(mokksy::app()).await;
    let r = reqwest::get(format!("{base}/__mokksy/stubs?scope=a&unscoped=true")).await.unwrap();
    assert_eq!(r.status(), 400);
    assert_eq!(r.json::<Value>().await.unwrap()["error"], "scope and unscoped cannot be combined");
}
