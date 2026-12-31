//! The provider error kinds on the wire.
mod common;

use common::serve;
use serde_json::{json, Value};

async fn add(base: &str, path: &str, reply: Value) -> reqwest::Response {
    let stub = json!({"path": path, "reply": reply});
    reqwest::Client::new().post(format!("{base}/__mokksy/stubs")).json(&stub).send().await.unwrap()
}

/// Registers `reply` on `path`, calls it and returns the status and body.
async fn answer(base: &str, path: &str, reply: Value) -> (u16, Value) {
    assert_eq!(add(base, path, reply.clone()).await.status(), 201, "{reply}");
    let response = reqwest::get(format!("{base}{path}")).await.unwrap();
    assert_eq!(response.headers()["content-type"], "application/json");
    (response.status().as_u16(), response.json().await.unwrap())
}

#[tokio::test]
async fn each_provider_wraps_the_error_and_picks_the_type_by_status() {
    // [SRV-187]
    let base = serve(mokksy::app()).await;
    #[rustfmt::skip]
    let table = [
        (400, "invalid_request_error", "invalid_request_error", "INVALID_ARGUMENT"),
        (401, "invalid_request_error", "authentication_error", "UNAUTHENTICATED"),
        (402, "invalid_request_error", "billing_error", "INVALID_ARGUMENT"),
        (403, "invalid_request_error", "permission_error", "PERMISSION_DENIED"),
        (404, "invalid_request_error", "not_found_error", "NOT_FOUND"),
        (409, "invalid_request_error", "conflict_error", "ABORTED"),
        (413, "invalid_request_error", "request_too_large", "INVALID_ARGUMENT"),
        (418, "invalid_request_error", "invalid_request_error", "INVALID_ARGUMENT"),
        (429, "rate_limit_error", "rate_limit_error", "RESOURCE_EXHAUSTED"),
        (499, "invalid_request_error", "invalid_request_error", "CANCELLED"),
        (500, "server_error", "api_error", "INTERNAL"),
        (501, "server_error", "api_error", "UNIMPLEMENTED"),
        (502, "server_error", "api_error", "INTERNAL"),
        (503, "service_unavailable_error", "api_error", "UNAVAILABLE"),
        (504, "server_error", "timeout_error", "DEADLINE_EXCEEDED"),
        (529, "server_error", "overloaded_error", "INTERNAL"),
    ];
    for (status, openai, anthropic, gemini) in table {
        let reply = |kind: &str| json!({"kind": kind, "status": status, "message": "No"});
        assert_eq!(
            answer(&base, &format!("/o{status}"), reply("openai.error")).await,
            (status, json!({"error": {"message": "No", "type": openai, "param": null, "code": null}}))
        );
        assert_eq!(
            answer(&base, &format!("/a{status}"), reply("anthropic.error")).await,
            (status, json!({"type": "error", "error": {"type": anthropic, "message": "No"}}))
        );
        assert_eq!(
            answer(&base, &format!("/g{status}"), reply("gemini.error")).await,
            (status, json!({"error": {"code": status, "message": "No", "status": gemini}}))
        );
        assert_eq!(
            answer(&base, &format!("/l{status}"), reply("ollama.error")).await,
            (status, json!({"error": "No"}))
        );
    }
}

#[tokio::test]
async fn a_given_type_replaces_the_default() {
    // [SRV-187]
    let base = serve(mokksy::app()).await;
    for (kind, field) in
        [("openai.error", "/error/type"), ("anthropic.error", "/error/type"), ("gemini.error", "/error/status")]
    {
        let reply = json!({"kind": kind, "status": 429, "message": "No", "type": "custom"});
        let (_, body) = answer(&base, &format!("/{kind}"), reply).await;
        assert_eq!(body.pointer(field), Some(&json!("custom")), "{kind}");
    }
}

#[tokio::test]
async fn bad_error_replies_are_rejected_at_registration() {
    // [SRV-187]
    let base = serve(mokksy::app()).await;
    for kind in ["openai.error", "anthropic.error", "gemini.error", "ollama.error"] {
        for fields in [
            json!({"message": "No"}),
            json!({"status": 429}),
            json!({"status": 200, "message": "No"}),
            json!({"status": 399, "message": "No"}),
            json!({"status": 600, "message": "No"}),
            json!({"status": 65965, "message": "No"}),
            json!({"status": 429, "message": "No", "type": 1}),
        ] {
            let mut reply = fields;
            reply["kind"] = json!(kind);
            assert_eq!(add(&base, "/bad", reply.clone()).await.status(), 400, "{reply}");
        }
    }
    let typed = json!({"kind": "ollama.error", "status": 429, "message": "No", "type": "x"});
    assert_eq!(add(&base, "/bad", typed).await.status(), 400);
}

#[tokio::test]
async fn the_common_headers_field_sends_retry_after() {
    // [SRV-187, SRV-72]
    let base = serve(mokksy::app()).await;
    let reply = json!({"kind": "openai.error", "status": 429, "message": "No", "headers": {"retry-after": "1"}});
    assert_eq!(add(&base, "/limited", reply).await.status(), 201);
    let response = reqwest::get(format!("{base}/limited")).await.unwrap();
    assert_eq!(response.headers()["retry-after"], "1");
}

#[tokio::test]
async fn the_error_kinds_are_listed() {
    // [SRV-187, SRV-132]
    let kinds = common::client().await.list_kinds().await.unwrap().into_inner();
    for kind in ["openai.error", "anthropic.error", "gemini.error", "ollama.error"] {
        let listed = kinds.iter().find(|k| k.kind == kind).expect(kind);
        let has_type = listed.fields.iter().any(|f| f.name == "type");
        assert_eq!(has_type, kind != "ollama.error", "{kind}");
    }
}
