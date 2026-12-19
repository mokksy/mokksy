//! Provider-neutral encoders: plain HTTP (`raw`) and generic SSE (`sse`).
use crate::plan::{Frame, Framing, Plan, Step};
use crate::registry::{Field, Registry};
use crate::spec::{check_event, check_keys, str_of};
use serde_json::Value;

pub fn register(r: &mut Registry) {
    let ok = || Value::from(200);
    r.add_checked("raw", &[("status", Field::Int), ("body", Field::Any), ("contentType", Field::Str)], |spec, _, _| {
        let status = status_of(spec)?.unwrap_or(200);
        let (default_ct, body) = match spec.get("body") {
            None | Some(Value::Null) => ("application/json", String::new()),
            Some(Value::String(s)) => ("application/json", s.clone()),
            Some(v) => ("application/json", v.to_string()),
        };
        let content_type = str_of(spec, "contentType").unwrap_or(default_ct).into();
        Ok(Plan::Body { status, content_type, body })
    });
    r.add_checked("sse", &[("frames", Field::Array), ("status", Field::Int)], |spec, _, _| {
        let frames = spec.get("frames").and_then(Value::as_array).ok_or("sse needs `frames`")?;
        let steps = frames.iter().map(|f| frame_of(f).map(|frame| Step::Chunk { delay_ms: 0, frame }));
        Ok(Plan::Script { framing: Framing::Sse, steps: steps.collect::<Result<_, _>>()?, status: status_of(spec)? })
    });
    r.add_checked(
        "stream",
        &[("framing", Field::Str), ("steps", Field::Array), ("status", Field::Int)],
        |spec, _, _| {
            let framing = framing_of(spec)?;
            let steps = spec.get("steps").and_then(Value::as_array).ok_or("stream needs `steps`")?;
            Ok(Plan::Script {
                framing,
                steps: steps.iter().map(step_of).collect::<Result<_, _>>()?,
                status: status_of(spec)?,
            })
        },
    );
    r.add_checked("live", &[("framing", Field::Str), ("status", Field::Int)], |spec, _, _| {
        Ok(Plan::Live { framing: framing_of(spec)?, status: status_of(spec)? })
    });
    for kind in ["raw", "sse", "stream", "live"] {
        r.default_value(kind, "status", ok());
    }
    r.default_value("raw", "contentType", Value::from("application/json"));
    r.default_value("stream", "framing", Value::from("sse")).default_value("live", "framing", Value::from("sse"));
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

/// `{chunk, event?, delayMs?}`, `{error, event?, delayMs?}` (event defaults to `error`) or `{abort: true, delayMs?}`.
fn step_of(step: &Value) -> Result<Step, String> {
    check_keys(step, &["chunk", "error", "abort", "event", "delayMs"], "a stream step")?;
    let delay_ms = match step.get("delayMs") {
        None => 0,
        Some(v) => v.as_u64().ok_or_else(|| format!("step `delayMs` must be a non-negative integer, got {v}"))?,
    };
    let event = event_of(step)?;
    if let Some(chunk) = step.get("chunk") {
        Ok(Step::Chunk { delay_ms, frame: (event, text_of(chunk)) })
    } else if let Some(error) = step.get("error") {
        Ok(Step::Chunk { delay_ms, frame: (event.or_else(|| Some("error".into())), text_of(error)) })
    } else if step.get("abort").and_then(Value::as_bool) == Some(true) {
        Ok(Step::Abort { delay_ms })
    } else {
        Err("a stream step needs `chunk`, `error` or `abort: true`".into())
    }
}
