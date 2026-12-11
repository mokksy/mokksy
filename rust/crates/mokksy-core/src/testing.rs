//! Helpers for testing provider encoders (enabled by the `test-util` feature).
use crate::plan::Plan;
use crate::registry::Registry;
use serde_json::{json, Value};

/// Request counter passed to encoders, so generated ids are predictable (`chatcmpl-7`).
pub const ID: u64 = 7;

/// Validates `spec` against `registry` and runs its encoder for `request`.
pub fn plan(registry: &Registry, spec: Value, request: Value) -> Plan {
    let kind = spec["kind"].as_str().unwrap().to_string();
    registry.check_fields(&kind, &spec).unwrap();
    registry.get(&kind).unwrap()(&spec, &request, ID).unwrap()
}

/// Replaces `created` and `created_at` timestamps with `0`.
pub fn zero_time(mut v: Value) -> Value {
    for key in ["created", "created_at"] {
        if let Some(t) = v.get_mut(key) {
            *t = json!(0);
        }
    }
    v
}

/// Parses JSON (a non-JSON string becomes a JSON string) and zeroes its timestamps.
pub fn parse(s: &str) -> Value {
    zero_time(serde_json::from_str(s).unwrap_or_else(|_| json!(s)))
}

/// Encodes `spec` for a minimal request and returns the parsed 200 body.
pub fn body(registry: &Registry, spec: Value) -> Value {
    let Plan::Body { status: 200, body, .. } = plan(registry, spec, json!({"model": "m"})) else {
        panic!("expected a 200 body")
    };
    parse(&body)
}

/// Encodes `spec` for `request` and returns the SSE frames as `(event, parsed data)`.
pub fn events(registry: &Registry, spec: Value, request: Value) -> Vec<(Option<String>, Value)> {
    let Plan::Sse(frames) = plan(registry, spec, request) else { panic!("expected sse") };
    frames.into_iter().map(|(event, data)| (event, parse(&data))).collect()
}

/// Encodes `spec` for a minimal request and returns the parsed NDJSON lines.
pub fn lines(registry: &Registry, spec: Value) -> Vec<Value> {
    let Plan::Lines(lines) = plan(registry, spec, json!({"model": "m"})) else { panic!("expected ndjson") };
    lines.iter().map(|l| parse(l)).collect()
}
