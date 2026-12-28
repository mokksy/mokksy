//! Fallback handler: any non-admin request is matched against stubs and answered via the stub's encoder.
use crate::scope::split_scope;
use crate::stream::live::Registration;
use crate::stream::wire;
use crate::{body, log, registration, webhook, Shared, MAX_BODY_ENV};
use axum::{
    body::{to_bytes, Body},
    extract::State,
    http::{HeaderMap, HeaderName, Method, Uri},
    response::Response,
};
use mokksy_core::engine::Found;
use mokksy_core::plan::Plan;
use mokksy_core::request::{RawBody, Request, RequestBody};
use mokksy_core::stub::Stub;
use serde_json::{json, Value};
use std::collections::HashMap;
use std::sync::atomic::Ordering;
use std::sync::Arc;
use std::time::Duration;
use tokio::time::sleep;

/// Repeated headers are combined in arrival order: `, ` (RFC 9110 5.3), `; ` for `cookie` (RFC 9113 8.2.3).
pub(crate) fn headers_of(headers: &HeaderMap) -> HashMap<String, String> {
    let combined = |name: &HeaderName| {
        let values: Vec<_> = headers.get_all(name).iter().map(|v| String::from_utf8_lossy(v.as_bytes())).collect();
        values.join(if name == "cookie" { "; " } else { ", " })
    };
    headers.keys().map(|name| (name.as_str().to_owned(), combined(name))).collect()
}

pub(crate) async fn handle(
    State(s): State<Shared>,
    method: Method,
    uri: Uri,
    headers: HeaderMap,
    body: Body,
) -> Response {
    // a mistyped control URL is not a request to the mock, so it stays out of the journal
    if uri.path().starts_with("/__mokksy/") {
        return json_response(404, json!({"error": format!("unknown admin endpoint {method} {}", uri.path())}));
    }
    let (scope, path) = split_scope(uri.path());
    if scope == Some("") {
        return json_response(404, json!({"error": format!("empty scope id in {}", uri.path())}));
    }
    let bytes = to_bytes(body, s.max_body_bytes).await;
    let content_type = headers.get("content-type").and_then(|v| v.to_str().ok()).unwrap_or("").to_string();
    let mut req = Request {
        method: method.to_string(),
        path: path.into(),
        scope: scope.map(String::from),
        headers: headers_of(&headers),
        query: uri.query().map(String::from),
        ..Default::default()
    };
    match bytes {
        Ok(bytes) => {
            let content_type_lower = content_type.to_ascii_lowercase();
            let form = content_type_lower.starts_with("application/x-www-form-urlencoded")
                || content_type_lower.starts_with("multipart/");
            let raw = RawBody::from(Vec::from(bytes.clone()));
            let parsed = match raw.text().filter(|_| !form).and_then(|text| s.registry.decode_body(text)) {
                Some(decoded) => Some(decoded),
                None => body::parse(&content_type, bytes).await,
            };
            req.body = RequestBody::new(raw, parsed);
        }
        // journaled as unmatched, so `verifyNoUnexpectedRequests` sees it
        Err(e) => {
            let req = Arc::new(req);
            s.engine.record_too_large(&req);
            let hint =
                format!("cannot read request body: {e}; the limit is {} bytes, set {MAX_BODY_ENV}", s.max_body_bytes);
            log::request(&req, false, &format!("413 {hint}"));
            return json_response(413, json!({"error": hint}));
        }
    }
    let req = Arc::new(req);
    let lifecycle = s.lifecycle.read().await;
    let (stub, tied_with) = match s.engine.serve(&req) {
        Ok(Found { stub, tied_with }) => (stub, tied_with),
        Err(closest) => {
            let mut reply = json!({"error": "no matching stub", "path": req.path});
            let mut hint = String::new();
            if let Some(closest) = closest.map(|c| json!(c)) {
                hint = format!(", closest stub: {closest}");
                reply["closestStub"] = closest;
            }
            log::request(&req, false, &format!("404 no matching stub{hint}"));
            return json_response(404, reply);
        }
    };
    let name = stub.name.as_deref().map(|n| format!(" '{n}'")).unwrap_or_default();
    let id = stub.id.as_deref().unwrap_or_default();
    let tie = tied_with.map_or_else(String::new, |other| {
        let other = other.id.as_deref().unwrap_or_default();
        format!(" (warning: {other} matches equally well; {id} was registered first)")
    });
    log::request(&req, true, &format!("matched {id}{name}{tie}"));
    let mut response = respond(&s, &stub, &req, lifecycle).await;
    if let Err(e) = registration::apply_response_headers(&stub.respond, response.headers_mut()) {
        return json_response(500, json!({"error": e}));
    }
    response
}

async fn respond(
    s: &Shared,
    stub: &Arc<Stub>,
    req: &Request,
    lifecycle: tokio::sync::RwLockReadGuard<'_, ()>,
) -> Response {
    let spec = &stub.respond;
    let ms = |k: &str| Duration::from_millis(spec.get(k).and_then(Value::as_u64).unwrap_or(0));
    let plan = (stub.encoder)(spec, req, s.response_ids.fetch_add(1, Ordering::Relaxed)).and_then(|plan| {
        registration::check_plan(&plan)?;
        Ok(plan)
    });
    // before the first await: axum drops this future when the client leaves
    if plan.is_ok() {
        webhook::schedule(s, stub, req, ms("delayMs"));
    }
    match plan {
        Ok(Plan::Body { status, content_type, body }) => {
            drop(lifecycle);
            sleep(ms("delayMs")).await;
            log::response(&body);
            Response::builder().status(status).header("content-type", content_type).body(Body::from(body)).unwrap()
        }
        Ok(Plan::Script { framing, content_type, steps, status }) => {
            wire::script(framing, content_type, status, steps, ms("delayMs"), ms("chunkDelayMs"))
        }
        Ok(Plan::Live { framing, content_type, status }) => {
            let id = format!("stream-{}", s.response_ids.fetch_add(1, Ordering::Relaxed));
            let (commands, closed) =
                s.streams.register(id.clone(), req.path.clone(), req.scope.clone(), stub.id.clone());
            let mut response = wire::live(
                framing,
                content_type,
                status,
                commands,
                closed,
                ms("delayMs"),
                Registration { state: s.clone(), id: id.clone() },
            );
            response.headers_mut().insert(registration::STREAM_ID_HEADER, id.parse().expect("ascii id"));
            response
        }
        Err(e) => json_response(500, json!({"error": e})),
    }
}

fn json_response(status: u16, body: Value) -> Response {
    Response::builder()
        .status(status)
        .header("content-type", "application/json")
        .body(Body::from(body.to_string()))
        .unwrap()
}

#[cfg(test)]
mod tests {
    use super::*;
    use axum::http::HeaderValue;

    #[test]
    fn repeated_and_non_utf8_headers_are_combined() {
        // [SRV-136]
        let mut h = HeaderMap::new();
        h.append("x-tag", HeaderValue::from_static("a"));
        h.append("x-tag", HeaderValue::from_static("b"));
        h.append("cookie", HeaderValue::from_static("k=1"));
        h.append("cookie", HeaderValue::from_static("j=2"));
        h.insert("x-raw", HeaderValue::from_bytes(b"caf\xe9").unwrap());
        let got = headers_of(&h);
        assert_eq!(got["x-tag"], "a, b");
        assert_eq!(got["cookie"], "k=1; j=2");
        assert_eq!(got["x-raw"], "caf\u{fffd}");
    }

    #[tokio::test]
    async fn request_dependent_encoder_status_is_checked_before_rendering() {
        // [SRV-135]
        let mut registry = mokksy_core::registry::Registry::core();
        registry.add("test.echo-status", |_, req, _| {
            let status = req.headers.get("x-status").map_or(Ok(200), |value| value.parse::<u16>());
            Ok(Plan::json(status.map_err(|e| e.to_string())?, &json!({})))
        });
        let state = crate::new_state(registry, crate::DEFAULT_MAX_BODY_BYTES, Default::default(), "");
        let stub = serde_json::from_value(json!({"path": "/status", "respond": {"kind": "test.echo-status"}})).unwrap();
        registration::register(&state, stub, None).unwrap();
        let mut headers = HeaderMap::new();
        headers.insert("x-status", HeaderValue::from_static("1000"));
        let reply = handle(State(state), Method::GET, "/status".parse().unwrap(), headers, Body::empty()).await;
        assert_eq!(reply.status(), 500);
    }
}
