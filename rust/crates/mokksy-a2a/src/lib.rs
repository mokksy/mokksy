//! A2A mock encoders (<https://a2a-protocol.org/latest/specification/>). Requests are JSON-RPC 2.0 posted to `/`;
//! stubs match `/method` (`message/send`, `message/stream`, `tasks/get`, ...) and supply the reply.
//! The agent card is served with the generic `raw` kind on `GET /.well-known/agent-card.json`.
//!
//! - `a2a.result`: `{result}` -> JSON-RPC result, echoing the request `id` unless the spec sets `id`.
//! - `a2a.error`: `{code, message, data?}` -> JSON-RPC error.
//! - `a2a.stream`: `{events:[...], bare?}` -> SSE, one `data:` JSON-RPC result per event; `bare: true` sends the
//!   events unwrapped (the 1.0.0 REST-style stream).
//!
//! Method names and payload shapes come from the stub, so both 0.3.0 (`message/send`) and 1.0.0 (`SendMessage`) work.
use mokksy_core::plan::Plan;
use mokksy_core::registry::{Field, Registry};
use mokksy_core::spec::{jsonrpc, rpc_error};
use serde_json::Value;

/// The spec may pin the response `id` (legacy behaviour); otherwise the request's is echoed.
fn envelope(spec: &Value, req: &Value, key: &str, payload: Value) -> Value {
    let mut out = jsonrpc(req, key, payload);
    if let Some(id) = spec.get("id") {
        out["id"] = id.clone();
    }
    out
}

fn body(v: Value) -> Plan {
    Plan::Body { status: 200, content_type: "application/json".into(), body: v.to_string() }
}

const RESULT_FIELDS: &[(&str, Field)] = &[("result", Field::Any), ("id", Field::Any)];
const ERROR_FIELDS: &[(&str, Field)] =
    &[("code", Field::Int), ("message", Field::Str), ("data", Field::Any), ("id", Field::Any)];
const STREAM_FIELDS: &[(&str, Field)] = &[("events", Field::Array), ("bare", Field::Bool), ("id", Field::Any)];

pub fn register(r: &mut Registry) {
    r.add_checked("a2a.result", RESULT_FIELDS, |spec, req, _| {
        let result = spec.get("result").cloned().ok_or("a2a.result needs `result`")?;
        Ok(body(envelope(spec, req, "result", result)))
    });
    r.add_checked("a2a.error", ERROR_FIELDS, |spec, req, _| {
        Ok(body(envelope(spec, req, "error", rpc_error(spec, "a2a.error")?)))
    });
    r.add_checked("a2a.stream", STREAM_FIELDS, |spec, req, _| {
        let events = spec.get("events").and_then(Value::as_array).ok_or("a2a.stream needs `events`")?;
        let bare = spec.get("bare").and_then(Value::as_bool).unwrap_or(false);
        let data = |e: &Value| if bare { e.to_string() } else { envelope(spec, req, "result", e.clone()).to_string() };
        Ok(Plan::Sse(events.iter().map(|e| (None, data(e))).collect()))
    });
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn run(kind: &str, spec: Value, req: Value) -> Plan {
        let mut r = Registry::core();
        register(&mut r);
        r.get(kind).unwrap()(&spec, &req, 0).unwrap()
    }

    #[test]
    fn result_echoes_request_id_unless_pinned() {
        let Plan::Body { body, .. } = run("a2a.result", json!({"result": {"id": "t"}}), json!({"id": "9"})) else {
            panic!()
        };
        assert_eq!(serde_json::from_str::<Value>(&body).unwrap()["id"], "9");
        let Plan::Body { body, .. } = run("a2a.result", json!({"id": 1, "result": {}}), json!({"id": "9"})) else {
            panic!()
        };
        assert_eq!(serde_json::from_str::<Value>(&body).unwrap()["id"], 1);
    }

    #[test]
    fn stream_emits_one_envelope_per_event() {
        let Plan::Sse(f) =
            run("a2a.stream", json!({"events": [{"kind": "task"}, {"kind": "status-update"}]}), json!({"id": 5}))
        else {
            panic!()
        };
        assert_eq!(f.len(), 2);
        assert_eq!(
            serde_json::from_str::<Value>(&f[1].1).unwrap(),
            json!({"jsonrpc": "2.0", "id": 5, "result": {"kind": "status-update"}})
        );
    }

    #[test]
    fn bare_stream_skips_the_envelope() {
        let Plan::Sse(f) = run("a2a.stream", json!({"bare": true, "events": [{"statusUpdate": {}}]}), json!({"id": 5}))
        else {
            panic!()
        };
        assert_eq!(f[0].1, r#"{"statusUpdate":{}}"#);
    }

    #[test]
    fn error_needs_message() {
        let mut r = Registry::core();
        register(&mut r);
        assert!(r.get("a2a.error").unwrap()(&json!({}), &Value::Null, 0).is_err());
    }
}
