//! Fallback handler: any non-admin request is matched against stubs and answered via the stub's encoder.
use crate::registration::Transport;
use crate::reply::{Recorder, Reply};
use crate::scope::split_scope;
use crate::stream::live::Registration;
use crate::stream::{socket, wire};
use crate::{body, log, registration, webhook, Shared, MAX_BODY_ENV};
use axum::{
    body::{to_bytes, Body, Bytes},
    extract::{
        ws::{rejection::WebSocketUpgradeRejection, WebSocketUpgrade},
        FromRequestParts, State,
    },
    http::{header::UPGRADE, request::Parts, HeaderMap, HeaderName, HeaderValue},
    response::Response,
};
use mokksy_core::engine::Found;
use mokksy_core::plan::Plan;
use mokksy_core::request::Request;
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

/// The connection's offer to become a WebSocket, or why it made none.
type Upgrade = Result<WebSocketUpgrade, WebSocketUpgradeRejection>;

pub(crate) async fn handle(State(s): State<Shared>, request: axum::extract::Request) -> Response {
    let (mut parts, body) = request.into_parts();
    let upgrade = WebSocketUpgrade::from_request_parts(&mut parts, &s).await;
    let Parts { method, uri, headers, .. } = parts;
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
        Ok(bytes) => req.body = body::read(&s.registry, &content_type, bytes).await,
        // journaled as unmatched, so `verifyNoUnexpectedRequests` sees it
        Err(e) => {
            let _lifecycle = s.lifecycle.read().await;
            let req = Arc::new(req);
            let exchange = s.engine.record_too_large(&req);
            let hint =
                format!("cannot read request body: {e}; the limit is {} bytes, set {MAX_BODY_ENV}", s.max_body_bytes);
            log::request(&req, false, &format!("413 {hint}"));
            return recorded(&Reply::new(&s, &req, None, exchange), &req, 413, json!({"error": hint}));
        }
    }
    let req = Arc::new(req);
    let lifecycle = s.lifecycle.read().await;
    let Found { stub, tied_with, exchange } = match s.engine.serve(&req) {
        Ok(found) => found,
        Err(miss) => {
            let mut reply = json!({"error": "no matching stub", "path": req.path});
            let hint = log::closest_hint(miss.closest.as_ref());
            if let Some(closest) = miss.closest {
                reply["closestStub"] = json!(closest);
            }
            log::request(&req, false, &format!("404 no matching stub{hint}"));
            return recorded(&Reply::new(&s, &req, None, miss.exchange), &req, 404, reply);
        }
    };
    let name = stub.name.as_deref().map(|n| format!(" '{n}'")).unwrap_or_default();
    let id = stub.id.as_deref().unwrap_or_default();
    let tie = log::tie_warning(id, tied_with.as_deref());
    log::request(&req, true, &format!("matched {id}{name}{tie}"));
    let reply = Reply::new(&s, &req, Some(&stub), exchange);
    let (mut response, unrecorded) = respond(&s, &stub, &req, reply, upgrade, lifecycle).await;
    if let Err(e) = registration::apply_response_headers(&stub.reply, response.headers_mut()) {
        response = json_response(500, json!({"error": e}));
    }
    if let Some((reply, body)) = unrecorded {
        let content_type = response.headers().get("content-type").and_then(|v| v.to_str().ok()).unwrap_or("");
        let status = response.status().as_u16();
        if has_no_body(&req, status) {
            reply.bodiless(status);
        } else {
            reply.buffered(status, content_type, &body);
        }
    }
    response
}

/// A JSON reply of the server itself, journaled.
fn recorded(reply: &Reply, req: &Request, status: u16, body: Value) -> Response {
    let body = Bytes::from(body.to_string());
    if has_no_body(req, status) {
        reply.bodiless(status);
    } else {
        reply.buffered(status, "application/json", &body);
    }
    bytes_response(status, "application/json", body)
}

async fn respond(
    s: &Shared,
    stub: &Arc<Stub>,
    req: &Arc<Request>,
    reply: Reply,
    upgrade: Upgrade,
    lifecycle: tokio::sync::RwLockReadGuard<'_, ()>,
) -> (Response, Option<(Reply, Bytes)>) {
    let ms = |k| millis(&stub.reply, k);
    let plan = encode(s, stub, req).and_then(|plan| match plan {
        Plan::Reply { .. } => Err("this stub's kind returned a WebSocket reply to an HTTP request".into()),
        plan => Ok(plan),
    });
    // before the first await: axum drops this future when the client leaves
    if plan.is_ok() {
        webhook::schedule(s, stub, req, ms("delayMs"));
    }
    let stream_id = || format!("stream-{}", s.response_ids.fetch_add(1, Ordering::Relaxed));
    let buffered = |reply: Reply, status: u16, content_type: &str, body: Bytes| {
        (bytes_response(status, content_type, body.clone()), Some((reply, body)))
    };
    let failed = |reply: Reply, status: u16, error: &str| {
        buffered(reply, status, "application/json", json!({"error": error}).to_string().into())
    };
    match plan {
        Ok(Plan::Body { status, content_type, body }) => {
            drop(lifecycle);
            sleep(ms("delayMs")).await;
            log::response(&body);
            buffered(reply, status, &content_type, body.into())
        }
        Ok(Plan::Script { framing, content_type, steps, status }) => {
            let recorder = record_stream(reply, stub, req, status.unwrap_or(200), stream_id);
            let (initial, between) = (ms("delayMs"), ms("chunkDelayMs"));
            (wire::script(framing, content_type, status, steps, initial, between, recorder), None)
        }
        Ok(Plan::Live { framing, content_type, status }) => {
            let id = stream_id();
            let (path, scope, transport) = (req.path.clone(), req.scope.clone(), Transport::of(framing));
            let (_, commands, closed) = s.streams.register(id.clone(), path, scope, stub.id.clone(), transport, None);
            let recorder = record_stream(reply, stub, req, status.unwrap_or(200), || id.clone());
            let registration = Registration { state: s.clone(), id: id.clone() };
            let response =
                wire::live(framing, content_type, status, commands, closed, ms("delayMs"), registration, recorder);
            (with_stream_id(response, &id), None)
        }
        Ok(Plan::Socket { open }) => {
            let Ok(upgrade) = upgrade else {
                let (mut response, unrecorded) = failed(reply, 426, "this stub serves WebSocket upgrades only");
                response.headers_mut().insert(UPGRADE, HeaderValue::from_static("websocket"));
                return (response, unrecorded);
            };
            let id = stream_id();
            let response = socket::accept(s, upgrade, id.clone(), stub, (req, reply.exchange()), open);
            (with_stream_id(response, &id), None)
        }
        Ok(Plan::Reply { .. }) => unreachable!("turned into an error above"),
        Err(e) => failed(reply, 500, &e),
    }
}

fn has_no_body(req: &Request, status: u16) -> bool {
    req.method == "HEAD" || status == 204 || status == 304
}

/// Records the `response` of a streamed reply, and returns what records its chunks and end, unless it has no body.
fn record_stream(
    reply: Reply,
    stub: &Stub,
    req: &Request,
    status: u16,
    id: impl FnOnce() -> String,
) -> Option<Recorder> {
    if has_no_body(req, status) {
        reply.bodiless(status);
        return None;
    }
    let headers = stub.reply.get("headers").and_then(Value::as_object).into_iter().flatten();
    let mut lengths = headers.filter(|(name, _)| name.eq_ignore_ascii_case("content-length"));
    let length = lengths.next().and_then(|(_, value)| value.as_str()?.parse().ok());
    Some(reply.streamed(status, id(), length))
}

/// Runs the stub's encoder for `req` and checks that its plan can be carried out.
pub(crate) fn encode(s: &Shared, stub: &Stub, req: &Request) -> Result<Plan, String> {
    let plan = (stub.encoder)(&stub.reply, req, s.response_ids.fetch_add(1, Ordering::Relaxed))?;
    registration::check_plan(&plan)?;
    Ok(plan)
}

/// The optional duration in field `key` of a `reply` object.
pub(crate) fn millis(reply: &Value, key: &str) -> Duration {
    Duration::from_millis(reply.get(key).and_then(Value::as_u64).unwrap_or(0))
}

fn with_stream_id(mut response: Response, id: &str) -> Response {
    response.headers_mut().insert(registration::STREAM_ID_HEADER, id.parse().expect("ascii id"));
    response
}

fn json_response(status: u16, body: Value) -> Response {
    bytes_response(status, "application/json", body.to_string().into())
}

fn bytes_response(status: u16, content_type: &str, body: Bytes) -> Response {
    Response::builder().status(status).header("content-type", content_type).body(Body::from(body)).unwrap()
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
        let stub = serde_json::from_value(json!({"path": "/status", "reply": {"kind": "test.echo-status"}})).unwrap();
        registration::register(&state, stub, None).unwrap();
        let request = axum::http::Request::get("/status").header("x-status", "1000").body(Body::empty()).unwrap();
        let reply = handle(State(state), request).await;
        assert_eq!(reply.status(), 500);
    }
}
