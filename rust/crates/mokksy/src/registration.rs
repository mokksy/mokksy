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
        check_plan(plan)?;
        response_headers(respond).map(drop)
    })?;
    state.engine.register(stub)
}

/// Parses the headers of `respond.headers`.
pub(crate) fn response_headers(respond: &Value) -> Result<HeaderMap, String> {
    let mut headers = HeaderMap::new();
    for (name, value) in respond.get("headers").and_then(Value::as_object).into_iter().flatten() {
        let key = HeaderName::from_bytes(name.as_bytes()).map_err(|_| format!("invalid header name {name:?}"))?;
        let value = value.as_str().ok_or_else(|| format!("header {name:?} must be a string"))?;
        let value = HeaderValue::from_str(value).map_err(|_| format!("invalid value of header {name:?}"))?;
        headers.insert(key, value);
    }
    Ok(headers)
}

/// Checks that the status and content type can be carried over HTTP.
pub(crate) fn check_plan(plan: &Plan) -> Result<(), String> {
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
