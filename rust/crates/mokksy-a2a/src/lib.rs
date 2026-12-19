//! A2A mock encoders (<https://a2a-protocol.org/latest/specification/>). JSON-RPC 2.0 requests are posted to the
//! stub's path (default `/`); stubs match `/method` (`SendMessage`, `SendStreamingMessage`, `GetTask`, ...) and supply the reply.
//! The agent card is served with the generic `raw` kind on `GET <prefix>/.well-known/agent-card.json`.
//!
//! - `a2a.result`: `{result}` -> JSON-RPC result, echoing the request `id` unless the spec sets `id`.
//! - `a2a.error`: `{code, message, data?}` -> JSON-RPC error.
//! - `a2a.stream`: `{events:[...], bare?}` -> SSE, one `data:` JSON-RPC result per event; `bare: true` sends each event
//!   unwrapped, as the HTTP+JSON binding streams them (`POST /message:stream`). `error: {code, message, data?}` appends a
//!   JSON-RPC error event after the events (not with `bare`).
//!
//! Method names and payloads come from the stub, so 1.0.0 (`SendMessage`) and legacy 0.3.0 (`message/send`) both work.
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

const RESULT_FIELDS: &[(&str, Field)] = &[("result", Field::Any), ("id", Field::Any)];
const ERROR_FIELDS: &[(&str, Field)] =
    &[("code", Field::Int), ("message", Field::Str), ("data", Field::Any), ("id", Field::Any)];
const STREAM_FIELDS: &[(&str, Field)] =
    &[("events", Field::Array), ("bare", Field::Bool), ("error", Field::Any), ("id", Field::Any)];

pub fn register(r: &mut Registry) {
    r.add_checked("a2a.result", RESULT_FIELDS, |spec, req, _| {
        let result = spec.get("result").cloned().ok_or("a2a.result needs `result`")?;
        Ok(Plan::json(200, &envelope(spec, &req.body, "result", result)))
    });
    r.add_checked("a2a.error", ERROR_FIELDS, |spec, req, _| {
        Ok(Plan::json(200, &envelope(spec, &req.body, "error", rpc_error(spec, "a2a.error")?)))
    });
    r.add_checked("a2a.stream", STREAM_FIELDS, |spec, req, _| {
        let events = spec.get("events").and_then(Value::as_array).ok_or("a2a.stream needs `events`")?;
        let bare = spec.get("bare").and_then(Value::as_bool).unwrap_or(false);
        let data =
            |e: &Value| if bare { e.to_string() } else { envelope(spec, &req.body, "result", e.clone()).to_string() };
        let mut frames: Vec<_> = events.iter().map(|e| (None, data(e))).collect();
        if let Some(err) = spec.get("error").filter(|e| !e.is_null()) {
            if bare {
                return Err("a2a.stream `error` needs the JSON-RPC mode, not `bare`".into());
            }
            if err.get("code").is_some_and(|c| !c.is_i64()) {
                return Err("a2a.stream `error.code` must be an integer".into());
            }
            frames.push((None, envelope(spec, &req.body, "error", rpc_error(err, "a2a.stream error")?).to_string()));
        }
        Ok(Plan::sse(frames))
    });
    r.default_value("a2a.stream", "bare", Value::Bool(false));
}

#[cfg(test)]
mod tests {
    use super::*;
    use mokksy_core::testing::frames;
    use serde_json::json;

    fn run(kind: &str, spec: Value, req: Value) -> Plan {
        let mut r = Registry::core();
        register(&mut r);
        r.get(kind).unwrap()(&spec, &mokksy_core::testing::request(req), 0).unwrap()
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

    // [SRV-88]
    #[test]
    fn stream_emits_one_envelope_per_event() {
        let f = frames(run("a2a.stream", json!({"events": [{"task": {}}, {"statusUpdate": {}}]}), json!({"id": 5})));
        assert_eq!(f.len(), 2);
        assert_eq!(
            serde_json::from_str::<Value>(&f[1].1).unwrap(),
            json!({"jsonrpc": "2.0", "id": 5, "result": {"statusUpdate": {}}})
        );
    }

    // [SRV-77]
    #[test]
    fn stream_error_ends_with_a_jsonrpc_error() {
        let f = frames(run(
            "a2a.stream",
            json!({"events": [{"task": {}}], "error": {"code": -32001, "message": "gone", "data": {"k": 1}}}),
            json!({"id": 5}),
        ));
        assert_eq!(f.len(), 2);
        assert_eq!(
            serde_json::from_str::<Value>(&f[1].1).unwrap(),
            json!({"jsonrpc": "2.0", "id": 5, "error": {"code": -32001, "message": "gone", "data": {"k": 1}}})
        );
        let mut r = Registry::core();
        register(&mut r);
        let spec = json!({"bare": true, "events": [], "error": {"code": 1, "message": "m"}});
        assert!(r.get("a2a.stream").unwrap()(&spec, &mokksy_core::testing::request(json!({"id": 5})), 0).is_err());
        let spec = json!({"events": [], "error": {"code": "x", "message": "m"}});
        assert!(r.get("a2a.stream").unwrap()(&spec, &mokksy_core::testing::request(json!({"id": 5})), 0).is_err());
        let spec = json!({"events": [{}], "error": null});
        let f =
            frames(r.get("a2a.stream").unwrap()(&spec, &mokksy_core::testing::request(json!({"id": 5})), 0).unwrap());
        assert_eq!(f.len(), 1);
    }

    // [SRV-89]
    #[test]
    fn bare_stream_skips_the_envelope() {
        let f = frames(run("a2a.stream", json!({"bare": true, "events": [{"statusUpdate": {}}]}), json!({"id": 5})));
        assert_eq!(f[0].1, r#"{"statusUpdate":{}}"#);
    }

    #[test]
    fn error_needs_message() {
        let mut r = Registry::core();
        register(&mut r);
        assert!(r.get("a2a.error").unwrap()(&json!({}), &mokksy_core::testing::request(Value::Null), 0).is_err());
    }
}
