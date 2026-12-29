//! The event query: journal entries in order, filtered on the server.
mod common;

use common::serve;
use serde_json::{json, Value};

async fn server() -> (String, reqwest::Client) {
    (serve(mokksy::app()).await, reqwest::Client::new())
}

async fn post(http: &reqwest::Client, url: String, body: Value) {
    http.post(url).json(&body).send().await.unwrap();
}

async fn query(http: &reqwest::Client, url: &str, params: &str, body: Value) -> (u16, Option<String>, Value) {
    let response = http.post(format!("{url}/__mokksy/events/query{params}")).json(&body).send().await.unwrap();
    let status = response.status().as_u16();
    let dropped = response.headers().get("mokksy-journal-dropped-through").map(|v| v.to_str().unwrap().to_owned());
    (status, dropped, response.json().await.unwrap())
}

fn paths(events: &Value) -> Vec<&str> {
    events.as_array().unwrap().iter().map(|e| e["path"].as_str().unwrap()).collect()
}

#[tokio::test]
async fn events_come_in_seq_order_with_their_type() {
    // [SRV-160, SRV-161]
    let (url, http) = server().await;
    for path in ["/a", "/b", "/a"] {
        post(&http, format!("{url}{path}"), json!({})).await;
    }

    let (status, dropped, events) = query(&http, &url, "", json!({"type": "request"})).await;

    assert_eq!((status, dropped), (200, None));
    assert_eq!(paths(&events), ["/a", "/b", "/a"]);
    let seqs: Vec<u64> = events.as_array().unwrap().iter().map(|e| e["seq"].as_u64().unwrap()).collect();
    assert!(seqs.windows(2).all(|w| w[0] < w[1]), "{seqs:?}");
    assert_eq!(events[0]["type"], "request");
}

#[tokio::test]
async fn every_condition_of_a_query_must_hold() {
    // [SRV-161]
    let (url, http) = server().await;
    post(&http, format!("{url}/__mokksy/stubs"), json!({"id": "s", "path": "/a", "respond": {"kind": "raw"}})).await;
    for (path, n) in [("/a", 1), ("/a", 2), ("/b", 2)] {
        post(&http, format!("{url}{path}"), json!({"n": n})).await;
    }

    let by = |body| query(&http, &url, "", body);
    let (_, _, all) = by(json!({"type": "request"})).await;
    assert_eq!(paths(&by(json!({"type": "request", "path": "/b"})).await.2), ["/b"]);
    assert_eq!(paths(&by(json!({"type": "request", "stub": "s"})).await.2), ["/a", "/a"]);
    let (_, _, matched) = by(json!({"type": "request", "stub": "s", "match": [{"path": "/n", "equals": 2}]})).await;
    assert_eq!(matched.as_array().unwrap().len(), 1, "{matched}");
    assert_eq!(matched[0]["seq"], all[1]["seq"]);
    let (_, _, later) = by(json!({"type": "request", "afterSeq": all[1]["seq"]})).await;
    assert_eq!(paths(&later), ["/b"]);
}

#[tokio::test]
async fn a_scope_sees_only_its_events_and_clearing_keeps_seq_growing() {
    // [SRV-161, SRV-103, SRV-160]
    let (url, http) = server().await;
    post(&http, format!("{url}/__scope/one/a"), json!({})).await;
    post(&http, format!("{url}/__scope/two/b"), json!({})).await;

    let (_, _, one) = query(&http, &url, "?scope=one", json!({"type": "request"})).await;
    let (_, _, two) = query(&http, &url, "?scope=two", json!({"type": "request"})).await;
    assert_eq!((paths(&one), paths(&two)), (vec!["/a"], vec!["/b"]));

    http.delete(format!("{url}/__mokksy/requests")).send().await.unwrap();
    assert_eq!(query(&http, &url, "", json!({})).await.2, json!([]));
    post(&http, format!("{url}/c"), json!({})).await;
    let (_, _, after) = query(&http, &url, "", json!({})).await;
    assert!(after[0]["seq"].as_u64() > two[0]["seq"].as_u64(), "{after}");
}

#[tokio::test]
async fn an_invalid_query_is_refused() {
    // [SRV-161]
    let (url, http) = server().await;
    for body in [
        json!({"nope": 1}),
        json!({"type": "nope"}),
        json!({"afterSeq": -1}),
        json!({"match": [{"path": "/a"}]}),
        json!({"match": [{"path": "/a", "matches": "("}]}),
        json!({"match": [{"path": "nope", "equals": 1}]}),
    ] {
        let (status, _, reply) = query(&http, &url, "", body.clone()).await;
        assert_eq!(status, 400, "{body}");
        assert!(reply["error"].is_string(), "{body}: {reply}");
    }
}

#[tokio::test]
async fn a_query_reports_how_far_events_were_dropped() {
    // [SRV-161, SRV-150]
    let limits = mokksy::JournalLimits { max_entries: 8, ..Default::default() };
    let registry = mokksy::default_registry();
    let app = mokksy::app_with_journal_limits(registry, mokksy::DEFAULT_MAX_BODY_BYTES, limits).unwrap();
    let (url, http) = (serve(app).await, reqwest::Client::new());
    for i in 0..10 {
        post(&http, format!("{url}/p{i}"), json!({})).await;
    }

    let (_, through, events) = query(&http, &url, "", json!({})).await;
    let through: u64 = through.expect("events were dropped").parse().unwrap();
    assert_eq!(events[0]["seq"].as_u64(), Some(through + 1));

    let (_, seen, _) = query(&http, &url, "", json!({"afterSeq": through})).await;
    assert_eq!(seen, None, "nothing after this seq was dropped");
    let (_, other, _) = query(&http, &url, "?scope=idle", json!({})).await;
    assert_eq!(other, None, "the drops were of unscoped requests");
}

fn header<'a>(response: &'a reqwest::Response, name: &str) -> Option<&'a str> {
    response.headers().get(name).map(|v| v.to_str().unwrap())
}

#[tokio::test]
async fn a_query_gives_a_cursor_and_counts_past_its_limit() {
    // [SRV-161]
    let (url, http) = server().await;
    let ask = |body: Value| http.post(format!("{url}/__mokksy/events/query")).json(&body).send();
    for path in ["/a", "/a", "/b"] {
        post(&http, format!("{url}{path}"), json!({})).await;
    }

    let response = ask(json!({"type": "request", "path": "/a", "limit": 1})).await.unwrap();
    assert_eq!(header(&response, "x-mokksy-count"), Some("2"));
    let cursor: u64 = header(&response, "mokksy-journal-last-seq").unwrap().parse().unwrap();
    let first: Value = response.json().await.unwrap();
    assert_eq!(paths(&first), ["/a"]);
    assert_eq!(cursor, first[0]["seq"].as_u64().unwrap() + 5, "the newest entry, matched or not");

    let response = ask(json!({"limit": 0, "afterSeq": cursor})).await.unwrap();
    assert_eq!(header(&response, "x-mokksy-count"), Some("0"));
    assert_eq!(header(&response, "mokksy-journal-last-seq"), Some(cursor.to_string().as_str()));
}

#[tokio::test]
async fn dropped_through_counts_matched_entries_and_outlives_another_scope_clear() {
    // [SRV-161, SRV-103]
    let limits = mokksy::JournalLimits { max_entries: 8, ..Default::default() };
    let registry = mokksy::default_registry();
    let app = mokksy::app_with_journal_limits(registry, mokksy::DEFAULT_MAX_BODY_BYTES, limits).unwrap();
    let (url, http) = (serve(app).await, reqwest::Client::new());
    post(&http, format!("{url}/__mokksy/stubs"), json!({"path": "/a", "respond": {"kind": "raw"}})).await;
    post(&http, format!("{url}/__scope/one/a"), json!({})).await;
    post(&http, format!("{url}/a"), json!({})).await;
    for i in 0..10 {
        post(&http, format!("{url}/__scope/two/p{i}"), json!({})).await;
    }

    assert!(query(&http, &url, "?scope=one", json!({})).await.1.is_some(), "its matched entry was dropped");
    assert!(query(&http, &url, "?unscoped=true", json!({})).await.1.is_some());
    http.delete(format!("{url}/__mokksy/requests?scope=one")).send().await.unwrap();
    assert_eq!(query(&http, &url, "?scope=one", json!({})).await.1, None);
    assert!(query(&http, &url, "?scope=two", json!({})).await.1.is_some(), "scope two keeps its own");
    assert!(query(&http, &url, "?unscoped=true", json!({})).await.1.is_some());
    assert_eq!(query(&http, &url, "?scope=one&unscoped=true", json!({})).await.0, 400);
}

#[tokio::test]
async fn an_oversized_query_is_refused() {
    // [SRV-161, SRV-6]
    let url = serve(mokksy::app_with_limit(mokksy::default_registry(), 64)).await;
    let (status, _, reply) = query(&reqwest::Client::new(), &url, "", json!({"path": "x".repeat(100)})).await;
    assert_eq!(status, 413, "{reply}");
}

#[tokio::test]
async fn an_entry_names_its_time_and_the_exchange_it_belongs_to() {
    // [SRV-178, SRV-179]
    let (url, http) = server().await;
    post(&http, format!("{url}/a"), json!({})).await;

    let (_, _, events) = query(&http, &url, "", json!({})).await;

    assert!(events[0]["timestampMs"].as_u64().unwrap() > 0, "{events}");
    assert_eq!(events[0]["receivedAtMs"], Value::Null);
    assert_eq!(events[0]["exchange"], events[0]["seq"]);
}
