//! The journal keeps each request body exactly: UTF-8 as text, anything else as bytes.
mod common;

use base64::Engine;
use common::serve;
use serde_json::{json, Value};

fn b64(bytes: &[u8]) -> String {
    base64::engine::general_purpose::STANDARD.encode(bytes)
}

/// Posts `body` to `/p` of a fresh server and returns its journal entry.
async fn journaled(content_type: &str, body: Vec<u8>) -> Value {
    let url = serve(mokksy::app()).await;
    reqwest::Client::new()
        .post(format!("{url}/p"))
        .header("content-type", content_type)
        .body(body)
        .send()
        .await
        .unwrap();
    let entries: Value = reqwest::get(format!("{url}/__mokksy/requests")).await.unwrap().json().await.unwrap();
    entries[0].clone()
}

#[tokio::test]
async fn bytes_that_are_not_utf8_are_journaled_as_base64_only() {
    // [SRV-149]
    let bytes = b"\x89PNG\r\n\x1a\n\x00\xff".to_vec();
    let entry = journaled("application/octet-stream", bytes.clone()).await;
    assert_eq!(entry["bodyBase64"], b64(&bytes), "{entry}");
    assert_eq!(entry["body"], Value::Null, "{entry}");
    assert!(entry.get("bodyText").is_none(), "{entry}");
}

#[tokio::test]
async fn text_is_journaled_exactly_beside_its_parsed_form() {
    // [SRV-149, SRV-96]
    let text = "{ \"model\" :\n  \"m\" }";
    let entry = journaled("application/json", text.into()).await;
    assert_eq!(entry["bodyText"], text);
    assert_eq!(entry["body"], json!({"model": "m"}));
    assert!(entry.get("bodyBase64").is_none(), "{entry}");

    let plain = journaled("text/plain", "hello".into()).await;
    assert_eq!((&plain["bodyText"], &plain["body"]), (&json!("hello"), &json!("hello")));

    let empty = journaled("text/plain", Vec::new()).await;
    assert_eq!(empty["body"], Value::Null, "{empty}");
    assert!(empty.get("bodyText").is_none() && empty.get("bodyBase64").is_none(), "{empty}");

    let form = journaled("application/x-www-form-urlencoded", Vec::new()).await;
    assert_eq!(form["body"], json!({}));
    assert!(form.get("bodyText").is_none() && form.get("bodyBase64").is_none());
}

#[tokio::test]
async fn a_binary_upload_keeps_its_bytes_and_its_fields() {
    // [SRV-149, SRV-52]
    let mut body = b"--b\r\nContent-Disposition: form-data; name=\"f\"; filename=\"x.bin\"\r\n".to_vec();
    body.extend_from_slice(b"Content-Type: application/octet-stream\r\n\r\n\xff\x00\r\n--b--\r\n");
    let entry = journaled("multipart/form-data; boundary=b", body.clone()).await;
    assert_eq!(entry["bodyBase64"], b64(&body), "{entry}");
    assert_eq!(entry["body"]["f"]["filename"], "x.bin", "{entry}");
}

#[tokio::test]
async fn an_oversized_body_is_marked_as_dropped() {
    // [SRV-149, SRV-96]
    let url = serve(mokksy::app_with_limit(mokksy::default_registry(), 16)).await;
    reqwest::Client::new().post(format!("{url}/big")).body("x".repeat(64)).send().await.unwrap();
    let entries: Value = reqwest::get(format!("{url}/__mokksy/requests")).await.unwrap().json().await.unwrap();
    assert_eq!(entries[0]["bodyDropped"], "tooLarge", "{entries}");
    assert!(entries[0].get("bodyText").is_none(), "{entries}");
}

#[tokio::test]
async fn body_matchers_read_the_exact_bytes() {
    // [SRV-46, SRV-138, SRV-149]
    let url = serve(mokksy::app()).await;
    let http = reqwest::Client::new();
    for stub in [
        json!({"path": "/contains", "bodyContains": ["IHDR"], "respond": {"kind": "raw", "body": "contains"}}),
        json!({"path": "/regex", "match": [{"path": "text", "matches": "(?s-u)\\x89PNG.*"}],
               "respond": {"kind": "raw", "body": "regex"}}),
        json!({"path": "/lossy", "bodyContains": ["\u{fffd}"], "respond": {"kind": "raw", "body": "lossy"}}),
    ] {
        assert_eq!(http.post(format!("{url}/__mokksy/stubs")).json(&stub).send().await.unwrap().status(), 201);
    }
    let png = b"\x89PNG\r\n\x1a\n\x00\x00\x00\x0dIHDR\xff".to_vec();
    let status = |path: &'static str| {
        let request = http.post(format!("{url}{path}")).body(png.clone());
        async move { request.send().await.unwrap().status().as_u16() }
    };
    assert_eq!(status("/contains").await, 200);
    assert_eq!(status("/regex").await, 200);
    assert_eq!(status("/lossy").await, 404, "a decoded copy would contain U+FFFD");
}

#[tokio::test]
async fn counts_stay_exact_and_dropped_unmatched_requests_are_reported() {
    // [SRV-150, SRV-97]
    let limits = mokksy::JournalLimits { max_entries: 8, ..Default::default() };
    let registry = mokksy::default_registry();
    let app = mokksy::app_with_journal_limits(registry, mokksy::DEFAULT_MAX_BODY_BYTES, limits).unwrap();
    let url = serve(app).await;
    let http = reqwest::Client::new();
    let stub = json!({"id": "s", "path": "/hit", "respond": {"kind": "raw"}});
    http.post(format!("{url}/__mokksy/stubs")).json(&stub).send().await.unwrap().error_for_status().unwrap();

    let unmatched = || http.get(format!("{url}/__mokksy/unmatched")).send();
    assert!(!unmatched().await.unwrap().headers().contains_key("mokksy-journal-dropped-unmatched"));

    for path in ["/miss", "/hit", "/hit"].iter().copied().chain(std::iter::repeat_n("/miss", 10)) {
        http.get(format!("{url}{path}")).send().await.unwrap();
    }

    let matched = http.get(format!("{url}/__mokksy/requests?stub=s")).send().await.unwrap();
    assert_eq!(matched.headers()["x-mokksy-count"], "2");
    assert_eq!(matched.json::<Value>().await.unwrap(), json!([]), "both entries were dropped");
    assert_eq!(unmatched().await.unwrap().headers()["mokksy-journal-dropped-unmatched"], "7", "each with its response");
}

#[test]
fn a_journal_byte_limit_too_small_for_the_body_limit_is_refused() {
    // [SRV-150]
    let limits = mokksy::JournalLimits { max_bytes: 100, ..Default::default() };
    let error = mokksy::app_with_journal_limits(mokksy::default_registry(), 10, limits).unwrap_err();
    assert!(error.contains("MOKKSY_JOURNAL_MAX_BYTES"), "{error}");
}
