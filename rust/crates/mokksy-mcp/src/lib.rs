//! MCP mock encoders: stateless JSON-RPC 2.0 replies that echo the request `id`.
//!
//! The provider is method-agnostic on purpose: stubs match on `/method` and `/params/...` and supply the
//! `result`, so any MCP method (`tools/call`, `resources/read`, `server/discover`, ...) can be mocked without
//! the server baking in one protocol revision. There is no session state; any request can hit any stub.
use mokksy_core::plan::Plan;
use mokksy_core::registry::{Field, Registry};
use mokksy_core::spec::{jsonrpc, rpc_error};
use serde_json::Value;

fn result(spec: &Value, req: &Value) -> Result<Value, String> {
    Ok(jsonrpc(req, "result", spec.get("result").cloned().ok_or("mcp.result needs `result`")?))
}

fn error(spec: &Value, req: &Value) -> Result<Value, String> {
    Ok(jsonrpc(req, "error", rpc_error(spec, "mcp.error")?))
}

fn json_body(v: Value) -> Plan {
    Plan::Body { status: 200, content_type: "application/json".into(), body: v.to_string() }
}

const RESULT_FIELDS: &[(&str, Field)] = &[("result", Field::Any)];
const ERROR_FIELDS: &[(&str, Field)] = &[("code", Field::Int), ("message", Field::Str), ("data", Field::Any)];

pub fn register(r: &mut Registry) {
    r.add_checked("mcp.result", RESULT_FIELDS, |spec, req, _| result(spec, req).map(json_body));
    r.add_checked("mcp.error", ERROR_FIELDS, |spec, req, _| error(spec, req).map(json_body));
    // Streamable HTTP may answer with a single SSE `message` event instead of a JSON body.
    r.add_checked("mcp.result.sse", RESULT_FIELDS, |spec, req, _| {
        result(spec, req).map(|v| Plan::Sse(vec![(Some("message".into()), v.to_string())]))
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
    fn echoes_request_id_and_wraps_result() {
        let Plan::Body { body, .. } =
            run("mcp.result", json!({"result": {"tools": []}}), json!({"id": 7, "method": "tools/list"}))
        else {
            panic!("expected body")
        };
        assert_eq!(
            serde_json::from_str::<Value>(&body).unwrap(),
            json!({"jsonrpc": "2.0", "id": 7, "result": {"tools": []}})
        );
    }

    #[test]
    fn error_has_code_and_string_ids_are_preserved() {
        let Plan::Body { body, .. } = run("mcp.error", json!({"code": -32602, "message": "bad"}), json!({"id": "abc"}))
        else {
            panic!("expected body")
        };
        assert_eq!(
            serde_json::from_str::<Value>(&body).unwrap(),
            json!({"jsonrpc": "2.0", "id": "abc", "error": {"code": -32602, "message": "bad"}})
        );
    }

    #[test]
    fn missing_result_is_rejected() {
        let mut r = Registry::core();
        register(&mut r);
        assert!(r.get("mcp.result").unwrap()(&json!({}), &Value::Null, 0).is_err());
    }
}
