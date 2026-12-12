//! HTTP behaviour shared with the Kotlin Mokksy server.
mod common;

use common::serve;
use serde_json::{json, Value};

async fn add(base: &str, stub: Value) -> reqwest::Response {
    reqwest::Client::new().post(format!("{base}/__mokksy/stubs")).json(&stub).send().await.unwrap()
}

async fn get_json(url: String) -> Value {
    reqwest::get(url).await.unwrap().json().await.unwrap()
}

fn raw(body: &str) -> Value {
    json!({"kind": "raw", "body": body})
}

#[tokio::test]
async fn priority_breaks_ties_and_headers_are_sent() {
    // [SRV-41, SRV-72]
    let base = serve(mokksy::app()).await;
    add(&base, json!({"path": "/t.*", "pathIsRegex": true, "priority": -1, "respond": raw("generic")})).await;
    add(
        &base,
        json!({"path": "/things", "priority": 1,
        "respond": {"kind": "raw", "body": "special", "headers": {"x-id": "7", "content-type": "text/plain"}}}),
    )
    .await;

    let special = reqwest::get(format!("{base}/things")).await.unwrap();
    assert_eq!(special.headers()["x-id"], "7");
    assert_eq!(special.headers().get_all("content-type").iter().collect::<Vec<_>>(), ["text/plain"]);
    assert_eq!(special.text().await.unwrap(), "special");
    assert_eq!(reqwest::get(format!("{base}/toys")).await.unwrap().text().await.unwrap(), "generic");
}

#[tokio::test]
async fn invalid_stubs_are_rejected() {
    // [SRV-23, SRV-29]
    let base = serve(mokksy::app()).await;
    assert_eq!(add(&base, json!({"name": "a", "path": "/a", "respond": raw("")})).await.status(), 201);
    for bad in [
        json!({"name": "a", "path": "/b", "respond": raw("")}),
        json!({"path": "(", "pathIsRegex": true, "respond": raw("")}),
        json!({"path": "/b", "cookiePatterns": {"s": "["}, "respond": raw("")}),
        json!({"path": "/b", "respond": {"kind": "raw", "headers": {"bad header": "x"}}}),
    ] {
        assert_eq!(add(&base, bad.clone()).await.status(), 400, "{bad}");
    }
}

#[tokio::test]
async fn forms_and_multipart_match_by_field() {
    // [SRV-52]
    let base = serve(mokksy::app()).await;
    add(&base, json!({"path": "/form", "match": [{"path": "/user", "equals": "a b"}], "respond": raw("form")})).await;
    add(
        &base,
        json!({"path": "/upload", "match": [
            {"path": "/user", "equals": "alice"},
            {"path": "/avatar/filename", "contains": ".jpg"},
            {"path": "/avatar/contentType", "equals": "image/jpeg"}
        ], "respond": raw("uploaded")}),
    )
    .await;
    let http = reqwest::Client::new();

    let form = http
        .post(format!("{base}/form"))
        .header("content-type", "application/x-www-form-urlencoded")
        .body("user=a+b")
        .send()
        .await
        .unwrap();
    assert_eq!(form.text().await.unwrap(), "form");

    let body = "--B\r\nContent-Disposition: form-data; name=\"user\"\r\n\r\nalice\r\n\
        --B\r\nContent-Disposition: form-data; name=\"avatar\"; filename=\"me.jpg\"\r\n\
        Content-Type: image/jpeg\r\n\r\ndata\r\n--B--\r\n";
    let upload = http
        .post(format!("{base}/upload"))
        .header("content-type", "multipart/form-data; boundary=B")
        .body(body)
        .send()
        .await
        .unwrap();
    assert_eq!(upload.text().await.unwrap(), "uploaded");
}

#[tokio::test]
async fn multipart_follows_the_configured_body_limit() {
    let base = serve(mokksy::app_with_limit(mokksy::default_registry(), 4 << 20)).await;
    add(&base, json!({"path": "/upload", "match": [{"path": "/user", "equals": "alice"}], "respond": raw("ok")})).await;
    let body = format!(
        "--B\r\nContent-Disposition: form-data; name=\"user\"\r\n\r\nalice\r\n\
         --B\r\nContent-Disposition: form-data; name=\"blob\"\r\n\r\n{}\r\n--B--\r\n",
        "x".repeat(3 << 20)
    );

    let upload = reqwest::Client::new()
        .post(format!("{base}/upload"))
        .header("content-type", "multipart/form-data; boundary=B")
        .body(body)
        .send()
        .await
        .unwrap();

    assert_eq!(upload.status(), 200);
}

#[tokio::test]
async fn generated_ids_skip_explicit_ones() {
    // [SRV-21]
    let base = serve(mokksy::app()).await;
    assert_eq!(add(&base, json!({"id": "stub-0", "path": "/a", "respond": raw("")})).await.status(), 201);
    assert_eq!(add(&base, json!({"path": "/b", "respond": raw("")})).await.status(), 201);
}

#[tokio::test]
async fn match_counts_reset_without_dropping_stubs_and_misses_are_explained() {
    // [SRV-64, SRV-94]
    let base = serve(mokksy::app()).await;
    add(&base, json!({"name": "ping", "method": "GET", "path": "/ping", "respond": raw("pong")})).await;
    let count = || async { get_json(format!("{base}/__mokksy/stubs")).await[0]["matchCount"].clone() };
    assert_eq!(count().await, 0);
    reqwest::get(format!("{base}/ping?x=1")).await.unwrap();
    assert_eq!(count().await, 1);
    assert_eq!(get_json(format!("{base}/__mokksy/requests")).await[0]["query"], "x=1");

    let miss = get_json(format!("{base}/pong")).await;
    assert_eq!(miss["closestStub"]["name"], "ping");
    assert_eq!(miss["closestStub"]["failed"][0], "path: expected '/ping' but was '/pong'");

    // a stub that met no condition is not "close"
    let post = reqwest::Client::new().post(format!("{base}/other")).send().await.unwrap();
    assert!(post.json::<Value>().await.unwrap().get("closestStub").is_none());

    reqwest::Client::new().delete(format!("{base}/__mokksy/requests")).send().await.unwrap();
    assert_eq!(count().await, 0);
}

#[tokio::test]
async fn yaml_config_registers_stubs() {
    // [SRV-14, SRV-15]
    let yaml = r#"
stubs:
  - name: ping
    path: /ping
    response:
      body: Pong
      status: 201
      headers:
        Location: /ping/1
  - method: post
    path: /sse
    match:
      bodyContains: ["go"]
    response:
      type: sse
      chunks: [One, Two]
  - path: /feed
    response:
      type: stream
      contentType: text/plain
      chunks: ["a", "b"]
  - path: /text
    response:
      contentType: text/csv
      headers:
        Content-Type: text/html
      body: a,b
"#;
    let app = mokksy::app_with_config(mokksy::default_registry(), 1024, yaml).unwrap();
    let base = serve(app).await;

    let ping = reqwest::get(format!("{base}/ping")).await.unwrap();
    assert_eq!((ping.status().as_u16(), ping.headers()["location"].to_str().unwrap()), (201, "/ping/1"));
    let sse = reqwest::Client::new().post(format!("{base}/sse")).body("go").send().await.unwrap();
    assert_eq!(sse.text().await.unwrap(), "data: One\n\ndata: Two\n\n");
    let feed = reqwest::get(format!("{base}/feed")).await.unwrap();
    assert_eq!(feed.headers()["content-type"], "text/plain");
    assert_eq!(feed.text().await.unwrap(), "ab");

    assert_eq!(reqwest::get(format!("{base}/text")).await.unwrap().headers()["content-type"], "text/csv");

    for bad in [
        "stubs: [{path: /a, response: {type: sse, chunks: [a], status: 500}}]",
        "stubs: [{path: /a, method: BREW, response: {}}]",
        "stubs: [{path: /a, response: {type: sse}}]",
    ] {
        assert!(mokksy::app_with_config(mokksy::default_registry(), 1024, bad).is_err(), "{bad}");
    }
}

#[tokio::test]
async fn config_mixes_api_stubs_and_legacy_stubs() {
    // [SRV-16]
    let yaml = r#"
stubs:
  - name: hello
    method: POST
    path: /v1/chat/completions
    match:
      - path: /model
        equals: gpt-4o
    respond:
      kind: openai.chat
      text: Hello
  - path: /legacy
    response:
      body: Old
"#;
    let base = serve(mokksy::app_with_config(mokksy::default_registry(), 1024, yaml).unwrap()).await;

    let chat = reqwest::Client::new()
        .post(format!("{base}/v1/chat/completions"))
        .json(&serde_json::json!({"model": "gpt-4o", "messages": []}))
        .send()
        .await
        .unwrap();
    assert_eq!(chat.status().as_u16(), 200);
    assert!(chat.text().await.unwrap().contains("Hello"));
    let other = reqwest::Client::new()
        .post(format!("{base}/v1/chat/completions"))
        .json(&serde_json::json!({"model": "other", "messages": []}))
        .send()
        .await
        .unwrap();
    assert_eq!(other.status().as_u16(), 404, "the `match` of the file stub applies");
    assert_eq!(reqwest::get(format!("{base}/legacy")).await.unwrap().text().await.unwrap(), "Old");

    for (bad, named) in [
        ("stubs: [{name: neither, path: /a}]", "neither"),
        ("stubs: [{name: both, path: /a, respond: {kind: raw}, response: {}}]", "both"),
        ("stubs: [{name: unknown, path: /a, respond: {kind: no.such.kind}}]", "unknown"),
    ] {
        let err = mokksy::app_with_config(mokksy::default_registry(), 1024, bad).unwrap_err();
        assert!(err.to_string().contains(named), "{bad}: {err}");
    }
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn concurrent_calls_consume_a_once_stub_exactly_once_and_fall_back() {
    // [SRV-60, SRV-61, SRV-97]
    let base = serve(mokksy::app()).await;
    for (id, once) in [("first", true), ("rest", false)] {
        assert_eq!(add(&base, json!({"id":id,"path":"/race","once":once,"respond":raw(id)})).await.status(), 201);
    }
    let http = reqwest::Client::new();
    let replies = futures_util::future::join_all((0..16).map(|_| http.get(format!("{base}/race")).send())).await;
    let mut winners = 0;
    for reply in replies {
        let reply = reply.unwrap().error_for_status().unwrap().text().await.unwrap();
        match reply.as_str() {
            "first" => winners += 1,
            "rest" => (),
            _ => panic!("unexpected reply {reply}"),
        }
    }
    assert_eq!(winners, 1);
    for (id, count) in [("first", 1), ("rest", 15)] {
        let r = reqwest::get(format!("{base}/__mokksy/requests?stub={id}")).await.unwrap();
        assert_eq!(r.headers()["x-mokksy-count"], count.to_string().as_str());
        assert_eq!(r.json::<Vec<Value>>().await.unwrap().len(), count);
    }
}

#[tokio::test]
async fn a_more_specific_match_beats_priority_and_registration_order() {
    // [SRV-60, SRV-43]
    let base = serve(mokksy::app()).await;
    for stub in [
        json!({"path":"/items","priority":100,"respond":raw("fallback")}),
        json!({"path":"/items","query":{"owner":"a b"},"priority":-1,"respond":raw("specific")}),
    ] {
        assert_eq!(add(&base, stub).await.status(), 201);
    }
    for (query, expected) in [("?owner=a+b", "specific"), ("?owner=c", "fallback")] {
        assert_eq!(reqwest::get(format!("{base}/items{query}")).await.unwrap().text().await.unwrap(), expected);
    }
}

#[tokio::test]
async fn clearing_stubs_preserves_the_request_journal() {
    // [SRV-93, SRV-96]
    let base = serve(mokksy::app()).await;
    assert_eq!(add(&base, json!({"path":"/saved","id":"saved","respond":raw("ok")})).await.status(), 201);
    assert_eq!(reqwest::get(format!("{base}/saved")).await.unwrap().status(), 200);
    let response = reqwest::Client::new().delete(format!("{base}/__mokksy/stubs")).send().await.unwrap();
    assert_eq!(response.status(), 204);
    assert_eq!(get_json(format!("{base}/__mokksy/stubs")).await, json!([]));
    let history = get_json(format!("{base}/__mokksy/requests?stub=saved")).await;
    assert_eq!(history.as_array().unwrap().len(), 1);
    assert_eq!(history[0]["path"], "/saved");
}

#[tokio::test]
async fn stubs_are_listed_in_registration_order_with_their_match_counts() {
    // [SRV-91]
    let base = serve(mokksy::app()).await;
    for id in ["b", "a", "c"] {
        add(&base, json!({"id": id, "path": format!("/{id}"), "respond": raw("")})).await;
    }
    for path in ["/c", "/a", "/c"] {
        reqwest::get(format!("{base}{path}")).await.unwrap();
    }
    let list = || async {
        let stubs = get_json(format!("{base}/__mokksy/stubs")).await;
        stubs
            .as_array()
            .unwrap()
            .iter()
            .map(|s| (s["id"].as_str().unwrap().to_string(), s["matchCount"].as_u64().unwrap()))
            .collect::<Vec<_>>()
    };
    assert_eq!(list().await, [("b".into(), 0), ("a".into(), 1), ("c".into(), 2)]);

    reqwest::Client::new().delete(format!("{base}/__mokksy/requests")).send().await.unwrap();
    assert_eq!(list().await, [("b".into(), 0), ("a".into(), 0), ("c".into(), 0)]);
}

#[tokio::test]
async fn matchers_address_headers_and_query_and_misses_hide_header_patterns() {
    // [SRV-66, SRV-138, SRV-139]
    let base = serve(mokksy::app()).await;
    add(
        &base,
        json!({"name": "tenant", "path": "/t", "respond": raw("ok"),
        "match": [{"path": "header:x-tenant", "matches": "ac.*"}, {"path": "query:page", "equals": "2"}]}),
    )
    .await;
    let http = reqwest::Client::new();
    let get = |tenant: &str, page: &str| http.get(format!("{base}/t?page={page}")).header("x-tenant", tenant).send();
    assert_eq!(get("acme", "2").await.unwrap().text().await.unwrap(), "ok");

    let miss = get("zzz", "2").await.unwrap();
    assert_eq!(miss.status().as_u16(), 404);
    let text = miss.text().await.unwrap();
    assert!(text.contains("header 'x-tenant': mismatch"), "{text}");
    assert!(!text.contains("ac.*"), "{text}");
}
