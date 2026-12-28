//! Helpers for testing provider encoders (enabled by the `test-util` feature).
use crate::plan::{Frame, Plan, Step};
use crate::registry::Registry;
use crate::request::{Request, RequestBody};
use serde_json::{json, Value};

/// Request counter passed to encoders, so generated ids are predictable (`chatcmpl-7`).
pub const ID: u64 = 7;

/// Validates `spec` against `registry` and runs its encoder for `request`.
pub fn plan(registry: &Registry, spec: Value, request: Value) -> Plan {
    let kind = spec["kind"].as_str().unwrap().to_string();
    registry.check_fields(&kind, &spec).unwrap();
    registry.get(&kind).unwrap()(&spec, &self::request(request), ID).unwrap()
}

/// A request with only a body, for calling encoders directly.
pub fn request(body: Value) -> Request {
    Request { body: RequestBody::new(body.to_string().as_str(), Some(body)), ..Default::default() }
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
pub fn parse(s: impl AsRef<[u8]>) -> Value {
    let bytes = s.as_ref();
    zero_time(serde_json::from_slice(bytes).unwrap_or_else(|_| json!(String::from_utf8_lossy(bytes))))
}

/// Encodes `spec` for a minimal request and returns the parsed 200 body.
pub fn body(registry: &Registry, spec: Value) -> Value {
    let Plan::Body { status: 200, body, .. } = plan(registry, spec, json!({"model": "m"})) else {
        panic!("expected a 200 body")
    };
    parse(&body)
}

/// The frames of a plain script (`Plan::sse`, `Plan::lines`).
pub fn frames(plan: Plan) -> Vec<Frame> {
    let Plan::Script { steps, .. } = plan else { panic!("expected a script") };
    steps
        .into_iter()
        .map(|s| match s {
            Step::Chunk { frame: (event, data), .. } => (event, String::from_utf8(data).expect("a UTF-8 frame")),
            Step::Abort { .. } | Step::Close { .. } => panic!("unexpected end"),
        })
        .collect()
}

/// Encodes `spec` for `request` and returns the SSE frames as `(event, parsed data)`.
pub fn events(registry: &Registry, spec: Value, request: Value) -> Vec<(Option<String>, Value)> {
    frames(plan(registry, spec, request)).into_iter().map(|(event, data)| (event, parse(&data))).collect()
}

/// Encodes `spec` for a minimal request and returns the parsed NDJSON lines.
pub fn lines(registry: &Registry, spec: Value) -> Vec<Value> {
    frames(plan(registry, spec, json!({"model": "m"}))).iter().map(|(_, l)| parse(l)).collect()
}
