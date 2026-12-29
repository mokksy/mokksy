//! Drives the real server through the client generated from `mokksy-client/openapi.yaml`.
//! If the server drifts from the spec, these calls fail to decode or return the wrong status.
mod common;

use common::{client, serve};
use mokksy_client::{types, Client, ClientInfo};
use mokksy_core::registry::Field;
use serde_json::json;

fn stub(path: &str) -> types::Stub {
    serde_json::from_value(json!({
        "path": path, "method": "POST",
        "match": [{"path": "/model", "equals": "m"}],
        "respond": {"kind": "raw", "status": 200, "body": "hi"}
    }))
    .unwrap()
}

/// The request entries of a journal list.
fn requests(events: Vec<types::Event>) -> Vec<types::RequestEvent> {
    let request = |event| match event {
        types::Event::RequestEvent(request) => request,
        other => panic!("not a request: {other:?}"),
    };
    events.into_iter().map(request).collect()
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
async fn openapi_document_is_served_byte_for_byte() {
    // [SRV-162]
    let base = serve(mokksy::app()).await;
    let reply = reqwest::get(format!("{base}/__mokksy/openapi.yaml")).await.unwrap();
    assert_eq!((reply.status().as_u16(), reply.headers()["content-type"].to_str().unwrap()), (200, "application/yaml"));
    assert_eq!(reply.text().await.unwrap(), mokksy_client::OPENAPI);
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

    let all = requests(c.list_requests(None, None, None).await.unwrap().into_inner());
    assert_eq!(all.len(), 2);
    assert!(all.iter().any(|e| e.path == "/hit" && e.matched_stub.is_some()));
    let unmatched = requests(c.list_unmatched(None, None, None).await.unwrap().into_inner());
    assert_eq!(unmatched.len(), 1);
    assert_eq!(unmatched[0].path, "/miss");

    c.reset(None, None).await.unwrap();
    assert!(requests(c.list_requests(None, None, None).await.unwrap().into_inner()).is_empty());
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

    let unmatched = requests(Client::new(&url).unwrap().list_unmatched(None, None, None).await.unwrap().into_inner());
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
async fn kinds_publish_kind_specific_defaults() {
    // [SRV-132, SRV-144]
    let kinds = client().await.list_kinds().await.unwrap().into_inner();
    let default = |kind: &str, field: &str| {
        let k = kinds.iter().find(|k| k.kind == kind).unwrap();
        k.fields.iter().find(|f| f.name == field).unwrap().default.clone()
    };
    assert_eq!(default("raw", "status"), Some(json!(200)));
    assert_eq!(default("raw", "contentType"), None);
    assert_eq!(default("raw", "body"), None);
    assert_eq!(default("stream", "framing"), Some(json!("sse")));
    assert_eq!(default("a2a.stream", "bare"), Some(json!(false)));
    assert_eq!(default("anthropic.messages", "finishReason"), None);
    assert_eq!(default("openai.chat", "finishReason"), None);
    assert_eq!(default("gemini.generate", "finishReason"), Some(json!("STOP")));
    assert_eq!(default("ollama.chat", "finishReason"), Some(json!("stop")));
    assert_eq!(default("raw", "delayMs"), Some(json!(0)));
    assert_eq!(default("raw", "headers"), Some(json!({})));
}

#[tokio::test]
async fn kinds_publish_only_the_defaults_their_provider_declares() {
    // [SRV-132]
    let mut registry = mokksy::default_registry();
    registry
        .add_checked("gemini.custom", &[("finishReason", Field::Str), ("tone", Field::Str)], |_, _, _| {
            Ok(mokksy_core::plan::Plan::sse(vec![]))
        })
        .default_value("gemini.custom", "tone", json!("calm"));
    registry.add_checked("gemini.generate", &[("finishReason", Field::Str)], |_, _, _| {
        Ok(mokksy_core::plan::Plan::sse(vec![]))
    });
    let c = Client::new(&serve(mokksy::app_with(registry)).await).unwrap();

    let kinds = c.list_kinds().await.unwrap().into_inner();
    let custom = kinds.iter().find(|k| k.kind == "gemini.custom").unwrap();
    let default = |field: &str| custom.fields.iter().find(|f| f.name == field).unwrap().default.clone();
    assert_eq!(default("finishReason"), None, "a kind name prefix must not imply a default");
    assert_eq!(default("tone"), Some(json!("calm")));
    assert_eq!(default("delayMs"), Some(json!(0)));
    let replaced = kinds.iter().find(|k| k.kind == "gemini.generate").unwrap();
    let finish = replaced.fields.iter().find(|f| f.name == "finishReason").unwrap();
    assert_eq!(finish.default, None, "a replaced kind drops the bundled defaults");
}

#[tokio::test]
async fn unchecked_kind_lists_only_common_fields() {
    // [SRV-132]
    let mut registry = mokksy::default_registry();
    registry.add("custom.any", |_, _, _| Ok(mokksy_core::plan::Plan::sse(vec![])));
    let c = Client::new(&serve(mokksy::app_with(registry)).await).unwrap();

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

    let all = requests(c.list_requests(None, None, None).await.unwrap().into_inner());
    let e = all.iter().find(|e| e.path == "/tagged").unwrap();
    assert_eq!(e.headers["x-tag"], "a, b");
    assert!(now() - e.timestamp_ms < 60_000);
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

    let all = requests(c.list_requests(None, None, None).await.unwrap().into_inner());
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
        let got = requests(c.list_unmatched(None, Some(id), None).await.unwrap().into_inner());
        got.into_iter().map(|e| e.path).collect()
    }
    assert_eq!(paths(&c, &a).await, ["/a"]);
    assert_eq!(paths(&c, &b).await, ["/b", "/b"]);
    assert!(paths(&c, "nope").await.is_empty());
    assert_eq!(requests(c.list_unmatched(None, None, None).await.unwrap().into_inner()).len(), 3);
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
    let journaled = requests(c.list_unmatched(None, None, None).await.unwrap().into_inner());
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
    let found = requests(c.list_unmatched(None, Some(&id), None).await.unwrap().into_inner());
    assert_eq!(found.len(), 1);
    assert_eq!(found[0].scope.as_deref(), Some("s1"));
}

fn fixtures() -> Vec<(String, serde_json::Value)> {
    let dir = concat!(env!("CARGO_MANIFEST_DIR"), "/../mokksy-client/fixtures");
    let mut all: Vec<(String, serde_json::Value)> = std::fs::read_dir(dir)
        .unwrap()
        .map(|e| e.unwrap().path())
        .filter(|p| p.extension().is_some_and(|e| e == "json"))
        .map(|p| {
            (
                p.file_stem().unwrap().to_string_lossy().into(),
                serde_json::from_slice(&std::fs::read(&p).unwrap()).unwrap(),
            )
        })
        .collect();
    all.sort_by(|a, b| a.0.cmp(&b.0));
    all
}

#[tokio::test]
async fn a_bare_stub_gets_the_defaults_of_the_spec() {
    // [SRV-144]
    let c = client().await;
    let base = c.baseurl().to_string();
    let bare: types::Stub = serde_json::from_value(json!({"path": "/bare", "respond": {"kind": "raw"}})).unwrap();
    c.add_stub(None, None, &bare).await.unwrap();
    let http = reqwest::Client::new();
    let started = std::time::Instant::now();
    for method in [reqwest::Method::GET, reqwest::Method::POST, reqwest::Method::PUT, reqwest::Method::GET] {
        let reply = http.request(method, format!("{base}/bare")).send().await.unwrap();
        assert_eq!(reply.status(), 200);
        assert_eq!(reply.headers()["content-type"], "application/json");
        assert_eq!(reply.text().await.unwrap(), "");
    }
    assert!(started.elapsed() < std::time::Duration::from_millis(500), "no delay by default");
    let listed = c.list_stubs(None, None).await.unwrap().into_inner();
    assert!(listed.iter().any(|s| s.path == "/bare" && s.method.is_none()), "not once, any method");
}

#[tokio::test]
async fn golden_fixtures_register_and_round_trip_without_defaults() {
    // [SRV-144]
    let c = client().await;
    let base = c.baseurl().to_string();
    let all = fixtures();
    assert!(!all.is_empty());
    for (name, fixture) in &all {
        let stub: types::Stub = serde_json::from_value(fixture.clone()).unwrap();
        assert_eq!(&serde_json::to_value(&stub).unwrap(), fixture, "{name}: the client must omit defaults");
        c.add_stub(None, None, &stub).await.unwrap_or_else(|e| panic!("{name}: {e}"));
    }
    let hello = reqwest::get(format!("{base}/hello")).await.unwrap();
    assert_eq!((hello.status().as_u16(), hello.headers()["content-type"].to_str().unwrap()), (200, "text/plain"));
    assert_eq!(hello.text().await.unwrap(), "hello");
}

#[tokio::test]
async fn openapi_examples_are_what_the_server_accepts_and_returns() {
    // [SRV-162]
    let spec: serde_json::Value = serde_saphyr::from_str(mokksy_client::OPENAPI).unwrap();
    fn parse<T: serde::de::DeserializeOwned>(spec: &serde_json::Value, schema: &str) -> T {
        let example = spec["components"]["schemas"][schema]["example"].clone();
        serde_json::from_value(example).unwrap_or_else(|e| panic!("{schema}: {e}"))
    }
    let c = client().await;
    c.add_stub(None, None, &parse(&spec, "Stub")).await.unwrap();
    c.query_events(None, None, &parse(&spec, "EventQuery")).await.unwrap();
    parse::<types::Matcher>(&spec, "Matcher");
    parse::<types::Webhook>(&spec, "Webhook");
    parse::<types::Respond>(&spec, "Respond");
    parse::<types::StreamCommand>(&spec, "StreamCommand");
    parse::<types::StubInfo>(&spec, "StubInfo");
    parse::<types::StubCreated>(&spec, "StubCreated");
    parse::<types::KindInfo>(&spec, "KindInfo");
    parse::<types::FieldInfo>(&spec, "FieldInfo");
    parse::<types::StreamInfo>(&spec, "StreamInfo");
    parse::<types::Error>(&spec, "Error");
    parse::<types::ClosestStub>(&spec, "ClosestStub");
    parse::<types::Event>(&spec, "Event");
}

#[test]
fn openapi_defaults_equal_what_the_server_parses_from_an_empty_stub() {
    // [SRV-144]
    let spec: serde_json::Value = serde_saphyr::from_str(mokksy_client::OPENAPI).unwrap();
    let defaults_of = |schema: &str| -> serde_json::Map<String, serde_json::Value> {
        let props = &spec["components"]["schemas"][schema]["properties"];
        props.as_object().unwrap().iter().filter_map(|(k, v)| Some((k.clone(), v.get("default")?.clone()))).collect()
    };
    let parsed: mokksy_core::stub::StubSpec = serde_json::from_value(json!({"path": "/p", "respond": {}})).unwrap();
    let server = json!({
        "pathIsRegex": parsed.path_is_regex, "priority": parsed.priority, "once": parsed.once,
        "headers": parsed.headers, "query": parsed.query, "cookies": parsed.cookies,
        "cookiePatterns": parsed.cookie_patterns, "absentCookies": parsed.absent_cookies,
        "bodyContains": parsed.body_contains,
    });
    let mut expected = server.as_object().unwrap().clone();
    expected.insert("match".into(), json!([]));
    expected.insert("then".into(), json!([]));
    assert!(parsed.matchers.is_empty());
    assert!(parsed.then.is_empty());
    assert_eq!(defaults_of("Stub"), expected);
    assert_eq!(defaults_of("Matcher"), json!({"epsilon": 1e-6}).as_object().unwrap().clone());
    assert_eq!(
        defaults_of("Respond"),
        json!({"delayMs": 0, "chunkDelayMs": 0, "headers": {}}).as_object().unwrap().clone()
    );
    let step = json!({"action": "webhook", "url": "http://localhost/"});
    let webhook: mokksy_core::stub::WebhookSpec = serde_json::from_value(step).unwrap();
    assert_eq!(
        defaults_of("Webhook"),
        json!({"delayMs": webhook.delay_ms, "headers": webhook.headers}).as_object().unwrap().clone()
    );
}
