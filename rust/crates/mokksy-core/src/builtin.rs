//! Provider-neutral encoders: plain HTTP (`raw`) and generic SSE (`sse`).
use crate::plan::{Frame, Framing, Plan, Step};
use crate::registry::{Field, Registry};
use crate::spec::{check_event, check_keys, str_of};
use base64::Engine;
use serde_json::Value;

pub fn register(r: &mut Registry) {
    let ok = || Value::from(200);
    let raw = &[("status", Field::Int), ("body", Field::Any), ("bodyBase64", Field::Str), ("contentType", Field::Str)];
    r.add_checked("raw", raw, |spec, _, _| {
        let status = status_of(spec)?.unwrap_or(200);
        let content_type = |default: &str| str_of(spec, "contentType").unwrap_or(default).to_string();
        let present = |k| spec.get(k).filter(|v| !v.is_null());
        match (present("body"), present("bodyBase64")) {
            (Some(_), Some(_)) => Err("`body` and `bodyBase64` are mutually exclusive".into()),
            (None, Some(b)) => {
                let body = base64_of(b, "bodyBase64")?;
                Ok(Plan::Body { status, content_type: content_type("application/octet-stream"), body })
            }
            (body, None) => Ok(Plan::Body {
                status,
                content_type: content_type("application/json"),
                body: body.map(text_of).unwrap_or_default().into_bytes(),
            }),
        }
    });
    r.add_checked("sse", &[("frames", Field::Array), ("status", Field::Int)], |spec, _, _| {
        let frames = spec.get("frames").and_then(Value::as_array).ok_or("sse needs `frames`")?;
        let steps = frames.iter().map(|f| {
            frame_of(f).map(|(event, data)| Step::Chunk {
                delay_ms: 0,
                frame: (event, data.into_bytes()),
                binary: false,
            })
        });
        let steps = steps.collect::<Result<_, _>>()?;
        Ok(Plan::Script { framing: Framing::Sse, content_type: None, steps, status: status_of(spec)? })
    });
    r.add_checked(
        "stream",
        &[("framing", Field::Str), ("contentType", Field::Str), ("steps", Field::Array), ("status", Field::Int)],
        |spec, _, _| {
            let framing = framing_of(spec)?;
            let steps = spec.get("steps").and_then(Value::as_array).ok_or("stream needs `steps`")?;
            Ok(Plan::Script {
                framing,
                content_type: str_of(spec, "contentType").map(String::from),
                steps: steps.iter().map(|s| action_of(s, Shape::Step)).collect::<Result<_, _>>()?,
                status: status_of(spec)?,
            })
        },
    );
    r.add_checked(
        "live",
        &[("framing", Field::Str), ("contentType", Field::Str), ("status", Field::Int)],
        |spec, _, _| {
            let content_type = str_of(spec, "contentType").map(String::from);
            Ok(Plan::Live { framing: framing_of(spec)?, content_type, status: status_of(spec)? })
        },
    );
    r.add_checked("websocket", &[("open", Field::Array)], |spec, _, _| {
        Ok(Plan::Socket { open: socket_steps(spec, "open")? })
    });
    r.add_checked("websocketMessage", &[("steps", Field::Array)], |spec, _, _| {
        Ok(Plan::Reply { steps: socket_steps(spec, "steps")? })
    });
    r.default_value("websocket", "open", Value::Array(Vec::new()));
    r.default_value("websocketMessage", "steps", Value::Array(Vec::new()));
    for kind in ["raw", "sse", "stream", "live"] {
        r.default_value(kind, "status", ok());
    }
    r.default_value("stream", "framing", Value::from("sse")).default_value("live", "framing", Value::from("sse"));
}

/// The optional list of WebSocket steps in `key`.
fn socket_steps(spec: &Value, key: &str) -> Result<Vec<Step>, String> {
    let steps = spec.get(key).and_then(Value::as_array).into_iter().flatten();
    steps.map(|s| action_of(s, Shape::SocketStep)).collect()
}

/// The optional `status`; whether it is a valid HTTP status is checked at registration.
fn status_of(spec: &Value) -> Result<Option<u16>, String> {
    let status = spec.get("status").filter(|v| !v.is_null());
    status
        .map(|v| v.as_u64().and_then(|s| u16::try_from(s).ok()).ok_or_else(|| format!("invalid status {v}")))
        .transpose()
}

/// `{data?, event?}`
fn frame_of(frame: &Value) -> Result<Frame, String> {
    check_keys(frame, &["data", "event"], "an sse frame")?;
    Ok((event_of(frame)?, frame.get("data").map(text_of).unwrap_or_default()))
}

/// The optional SSE `event` name of a frame or step; `null` counts as absent.
fn event_of(item: &Value) -> Result<Option<String>, String> {
    match item.get("event") {
        None | Some(Value::Null) => Ok(None),
        Some(Value::String(e)) => check_event(e).map(|()| Some(e.clone())),
        Some(other) => Err(format!("`event` must be a string, got {other}")),
    }
}

fn framing_of(spec: &Value) -> Result<Framing, String> {
    let name = str_of(spec, "framing").unwrap_or("sse");
    Framing::parse(name).ok_or_else(|| format!("unknown framing '{name}' (sse, ndjson, raw)"))
}

fn text_of(v: &Value) -> String {
    v.as_str().map_or_else(|| v.to_string(), String::from)
}

/// Where an action is written, which decides the keys and actions it takes.
#[derive(Clone, Copy, PartialEq)]
enum Shape {
    /// A step of a `stream`.
    Step,
    /// A step of a `websocket` or `websocketMessage`, which may also close.
    SocketStep,
    /// A live command: a step to perform now.
    Command,
}

/// Parses a live command; it has the shape of a stream step, without `delayMs` and with `close`.
/// Whether the open stream has a form for it (`error` on a WebSocket, a close `code` on HTTP) is the transport's check.
pub fn command_of(command: &Value) -> Result<Step, String> {
    action_of(command, Shape::Command)
}

/// `{action, data?, dataBase64?, event?, delayMs?, code?, reason?}`: `chunk` and `error` (event defaults to `error`)
/// send a frame of `data` (a string as is, anything else as JSON) or of the decoded `dataBase64`; `abort` takes no
/// payload, `close` only an optional `code` and `reason`.
fn action_of(item: &Value, shape: Shape) -> Result<Step, String> {
    let (what, keys): (_, &[_]) = match shape {
        Shape::Command => ("a stream command", &["action", "data", "dataBase64", "event", "code", "reason"]),
        Shape::Step => ("a stream step", &["action", "data", "dataBase64", "event", "delayMs"]),
        Shape::SocketStep => {
            ("a websocket step", &["action", "data", "dataBase64", "event", "delayMs", "code", "reason"])
        }
    };
    check_keys(item, keys, what)?;
    let delay_ms = match item.get("delayMs") {
        None => 0,
        Some(v) => v.as_u64().ok_or_else(|| format!("step `delayMs` must be a non-negative integer, got {v}"))?,
    };
    let action = item.get("action").ok_or_else(|| format!("{what} needs `action`"))?;
    let action = action.as_str().ok_or_else(|| format!("`action` must be a string, got {action}"))?;
    let none_of = |taken: &[&str]| match taken.iter().find(|k| item.get(**k).is_some()) {
        Some(k) => Err(format!("`{action}` takes no `{k}`")),
        None => Ok(()),
    };
    const PAYLOAD: [&str; 3] = ["data", "dataBase64", "event"];
    const STATUS: [&str; 2] = ["code", "reason"];
    match action {
        "chunk" | "error" => {
            none_of(&STATUS)?;
            let event = event_of(item)?;
            let event = if action == "error" { event.or_else(|| Some("error".into())) } else { event };
            Ok(Step::Chunk {
                delay_ms,
                frame: (event, payload_of(item.get("data"), item.get("dataBase64"))?),
                binary: item.get("dataBase64").is_some(),
            })
        }
        "abort" => none_of(&PAYLOAD).and_then(|()| none_of(&STATUS)).map(|()| Step::Abort { delay_ms }),
        "close" if shape != Shape::Step => {
            none_of(&PAYLOAD)?;
            Ok(Step::Close { delay_ms, status: close_status_of(item)? })
        }
        "close" => Err("`close` is a live command; a script ends after its last step".into()),
        other => Err(format!(
            "unknown action `{other}`, expected chunk, error, abort{}",
            if shape == Shape::Step { "" } else { " or close" }
        )),
    }
}

/// The optional `code` (RFC 6455 7.4) and `reason` of a close; a reason alone gets the normal code. The transport
/// checks what a close frame can carry, so it covers providers' steps too.
fn close_status_of(item: &Value) -> Result<Option<(u16, String)>, String> {
    let present = |k| item.get(k).filter(|v| !v.is_null());
    let (code, reason) = (present("code"), present("reason"));
    if code.is_none() && reason.is_none() {
        return Ok(None);
    }
    let code = match code {
        None => 1000,
        Some(v) => v.as_u64().and_then(|c| u16::try_from(c).ok()).ok_or_else(|| format!("invalid close code {v}"))?,
    };
    let reason = reason.map(|v| v.as_str().ok_or_else(|| format!("`reason` must be a string, got {v}"))).transpose()?;
    Ok(Some((code, reason.unwrap_or_default().into())))
}

/// The bytes of a frame or webhook body; `data: null` is the JSON `null`, an absent payload is empty.
pub(crate) fn payload_of(data: Option<&Value>, data_base64: Option<&Value>) -> Result<Vec<u8>, String> {
    match (data, data_base64) {
        (Some(_), Some(_)) => Err("`data` and `dataBase64` are mutually exclusive".into()),
        (Some(data), None) => Ok(text_of(data).into_bytes()),
        (None, Some(encoded)) => base64_of(encoded, "dataBase64"),
        (None, None) => Ok(Vec::new()),
    }
}

fn base64_of(v: &Value, key: &str) -> Result<Vec<u8>, String> {
    let encoded = v.as_str().ok_or_else(|| format!("`{key}` must be a string, got {v}"))?;
    base64::engine::general_purpose::STANDARD.decode(encoded).map_err(|e| format!("invalid `{key}`: {e}"))
}
