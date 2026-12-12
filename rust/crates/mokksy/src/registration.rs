//! Turns a client's stub description into a registered [`Stub`]; shared by the admin API and the config file.
use crate::State;
use axum::http::{HeaderMap, HeaderName, HeaderValue};
use mokksy_core::plan::Plan;
use mokksy_core::stub::{Stub, StubSpec};
use serde_json::Value;

/// Validates and stores a stub.
pub(crate) fn register(
    state: &State,
    stub: mokksy_client::types::Stub,
    scope: Option<String>,
) -> Result<String, String> {
    let spec = serde_json::to_value(&stub)
        .and_then(serde_json::from_value::<StubSpec>)
        .map_err(|e| format!("invalid stub: {e}"))?;
    let stub = Stub::compile(spec, scope, &state.registry, |plan, respond| {
        check_plan(plan).and_then(|()| check_headers(respond))
    })?;
    state.engine.register(stub)
}

/// The headers of the stub's `respond.headers`, to set on its reply.
pub(crate) fn response_headers(stub: &Stub) -> HeaderMap {
    let mut headers = HeaderMap::new();
    for (name, value) in stub.respond.get("headers").and_then(Value::as_object).into_iter().flatten() {
        // `check_headers` validated every name and value when the stub was registered
        let name = HeaderName::from_bytes(name.as_bytes()).expect("validated at registration");
        let value = value.as_str().and_then(|v| v.parse().ok()).expect("validated at registration");
        headers.insert(name, value);
    }
    headers
}

fn check_headers(respond: &Value) -> Result<(), String> {
    let Some(headers) = respond.get("headers").and_then(Value::as_object) else { return Ok(()) };
    for (name, value) in headers {
        HeaderName::from_bytes(name.as_bytes()).map_err(|_| format!("invalid header name {name:?}"))?;
        let value = value.as_str().ok_or_else(|| format!("header {name:?} must be a string"))?;
        HeaderValue::from_str(value).map_err(|_| format!("invalid value of header {name:?}"))?;
    }
    Ok(())
}

/// Rejects what could only fail once a request arrives: a status or header HTTP cannot carry.
fn check_plan(plan: &Plan) -> Result<(), String> {
    let status = match plan {
        Plan::Body { status, .. } => Some(*status),
        Plan::Script { status, .. } | Plan::Live { status, .. } => *status,
    };
    if let Some(status) = status {
        // hyper turns a 1xx response into a 500
        if !(200..=599).contains(&status) {
            return Err(format!("invalid status {status}, expected 200 to 599"));
        }
    }
    if let Plan::Body { content_type, .. } = plan {
        HeaderValue::from_str(content_type).map_err(|_| format!("invalid contentType {content_type:?}"))?;
    }
    Ok(())
}
