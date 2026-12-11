//! Fallback handler: any non-admin request is matched against stubs and answered via the stub's encoder.
use crate::live::{Open, Registration};
use crate::{body, wire, Shared, MAX_BODY_ENV};
use axum::{
    body::{to_bytes, Body},
    extract::State,
    http::{HeaderMap, HeaderName, Method, Uri},
    response::Response,
};
use mokksy_core::matching;
use mokksy_core::model::{Request, Stub};
use mokksy_core::registry::{Frame, Framing, Plan, Step};
use mokksy_core::store::Found;
use serde_json::{json, Value};
use std::io::{IsTerminal, Write};
use std::sync::atomic::Ordering;
use std::sync::OnceLock;
use std::time::Duration;
use tokio::time::sleep;

pub(crate) async fn handle(
    State(s): State<Shared>,
    method: Method,
    uri: Uri,
    headers: HeaderMap,
    body: Body,
) -> Response {
    // a mistyped control URL is not a request to the mock, so it stays out of the journal
    if uri.path().starts_with("/__mokksy/") {
        return json_response(404, json!({"error": format!("unknown admin endpoint {method} {}", uri.path())}));
    }
    let (scope, path) = split_scope(uri.path());
    let bytes = to_bytes(body, s.max_body_bytes).await;
    let content_type = headers.get("content-type").and_then(|v| v.to_str().ok()).unwrap_or("").to_string();
    let mut req = Request {
        method: method.to_string(),
        path: path.into(),
        scope: scope.map(String::from),
        headers: headers
            .iter()
            .filter_map(|(k, v)| Some((k.as_str().to_ascii_lowercase(), v.to_str().ok()?.to_string())))
            .collect(),
        query: uri.query().map(String::from),
        body: Value::Null,
        text: String::new(),
    };
    match bytes {
        Ok(bytes) => {
            req.text = String::from_utf8_lossy(&bytes).into_owned();
            req.body = body::parse(&content_type, bytes).await;
        }
        // journaled as unmatched, so `verifyNoUnexpectedRequests` sees it
        Err(e) => {
            s.journal.record(&req, None);
            let hint =
                format!("cannot read request body: {e}; the limit is {} bytes, set {MAX_BODY_ENV}", s.max_body_bytes);
            log(&req, false, &format!("413 {hint}"));
            return json_response(413, json!({"error": hint}));
        }
    }
    let found = s.stubs.find_and_record(&req, Some(&s.journal));
    let Some(Found { stub, tied_with }) = found else {
        let mut reply = json!({"error": "no matching stub", "path": req.path});
        if let Some(closest) = closest_stub(&s, &req) {
            reply["closestStub"] = closest;
        }
        let closest = reply.get("closestStub").map(|c| format!(", closest stub: {c}")).unwrap_or_default();
        log(&req, false, &format!("404 no matching stub{closest}"));
        return json_response(404, reply);
    };
    let name = stub.name.as_deref().map(|n| format!(" '{n}'")).unwrap_or_default();
    let id = stub.id.as_deref().unwrap_or_default();
    let tie = tied_with.map_or_else(String::new, |other| {
        let other = other.id.as_deref().unwrap_or_default();
        format!(" (warning: {other} matches equally well; {id} was registered first)")
    });
    log(&req, true, &format!("matched {id}{name}{tie}"));
    let mut response = respond(&s, &stub, &req).await;
    for (name, value) in stub.respond.get("headers").and_then(Value::as_object).into_iter().flatten() {
        let name = HeaderName::from_bytes(name.as_bytes()).expect("validated at registration");
        let value = value.as_str().and_then(|v| v.parse().ok()).expect("validated at registration");
        response.headers_mut().insert(name, value);
    }
    response
}

/// Prints the request to stderr; stdout carries only the line that clients read the port from.
/// Headers are left out, so API keys stay out of test logs.
fn log(req: &Request, ok: bool, outcome: &str) {
    let body = show(&req.text);
    let newline = if body.is_empty() { "" } else { "\n" };
    let scope = req.scope.as_ref().map(|s| format!("{SCOPE_PREFIX}{s}")).unwrap_or_default();
    // ANSI codes: dim prefix, bold request, green or red outcome
    let [dim, bold, tone, reset] = match (use_color(), ok) {
        (false, _) => [""; 4],
        (true, true) => ["\x1b[2m", "\x1b[1m", "\x1b[32m", "\x1b[0m"],
        (true, false) => ["\x1b[2m", "\x1b[1m", "\x1b[31m", "\x1b[0m"],
    };
    // not eprintln!, which panics when nobody reads stderr any more
    let _ = writeln!(
        std::io::stderr(),
        "{dim}mokksy:{reset} {bold}{} {scope}{}{reset} -> {tone}{outcome}{reset}{newline}{body}",
        req.method,
        req.path
    );
}

/// Truncates a body for the log and, on a colour terminal, highlights it when it looks like JSON.
fn show(text: &str) -> String {
    const MAX_CHARS: usize = 2000;
    let mut out: String = text.chars().take(MAX_CHARS).collect();
    let truncated = out.len() < text.len();
    if use_color() && matches!(out.trim_start().chars().next(), Some('{' | '[')) {
        out = highlight(&out);
    }
    if truncated {
        out.push_str("... (truncated)");
    }
    out
}

fn paint(code: &str, s: &str) -> String {
    if use_color() {
        format!("\x1b[{code}m{s}\x1b[0m")
    } else {
        s.into()
    }
}

/// Colours JSON tokens without parsing, so truncated bodies work too: keys cyan, strings green,
/// numbers yellow, `true`/`false`/`null` magenta.
fn highlight(text: &str) -> String {
    let c: Vec<char> = text.chars().collect();
    let (mut out, mut i) = (String::new(), 0);
    while i < c.len() {
        let end = if c[i] == '"' {
            let mut j = i + 1;
            while j < c.len() && c[j] != '"' {
                j += if c[j] == '\\' { 2 } else { 1 };
            }
            (j + 1).min(c.len())
        } else if c[i].is_ascii_digit() || c[i] == '-' {
            i + c[i..].iter().take_while(|x| x.is_ascii_digit() || "+-.eE".contains(**x)).count()
        } else if c[i].is_ascii_alphabetic() {
            i + c[i..].iter().take_while(|x| x.is_ascii_alphabetic()).count()
        } else {
            i + 1
        };
        let token: String = c[i..end].iter().collect();
        let code = match c[i] {
            '"' if c[end..].iter().find(|x| !x.is_whitespace()) == Some(&':') => "36",
            '"' => "32",
            '0'..='9' | '-' => "33",
            _ if matches!(token.as_str(), "true" | "false" | "null") => "35",
            _ => "",
        };
        out.push_str(&if code.is_empty() { token } else { format!("\x1b[{code}m{token}\x1b[0m") });
        i = end;
    }
    out
}

/// `NO_COLOR` wins, then `FORCE_COLOR` (for launchers that pipe stderr), then whether stderr is a terminal.
fn use_color() -> bool {
    static COLOR: OnceLock<bool> = OnceLock::new();
    *COLOR.get_or_init(|| {
        let var = |name| std::env::var(name).ok().filter(|v| !v.is_empty());
        var("NO_COLOR").is_none() && var("FORCE_COLOR").map_or_else(|| std::io::stderr().is_terminal(), |v| v != "0")
    })
}

/// The stub that met the most conditions (at least one) without matching, to explain a 404.
fn closest_stub(s: &Shared, req: &Request) -> Option<Value> {
    s.stubs
        .all()
        .into_iter()
        // never point at another scope's stub
        .filter(|stub| stub.scope.is_none() || stub.scope == req.scope)
        .map(|stub| (matching::evaluate(&stub, req), stub))
        .filter(|(e, _)| e.score > 0 && !e.failed.is_empty())
        .max_by_key(|(e, _)| e.score)
        .map(|(e, stub)| json!({"id": stub.id, "name": stub.name, "failed": e.failed}))
}

async fn respond(s: &Shared, stub: &Stub, req: &Request) -> Response {
    let spec = &stub.respond;
    let ms = |k: &str| Duration::from_millis(spec.get(k).and_then(Value::as_u64).unwrap_or(0));
    let encoder = s.registry.get(spec["kind"].as_str().unwrap_or("")).expect("validated at registration");
    match encoder(spec, &req.body, s.response_ids.fetch_add(1, Ordering::Relaxed)) {
        Ok(Plan::Body { status, content_type, body }) => {
            sleep(ms("delayMs")).await;
            let _ = writeln!(std::io::stderr(), "{}\n{}", paint("2", "mokksy: <- response"), show(&body));
            Response::builder().status(status).header("content-type", content_type).body(Body::from(body)).unwrap()
        }
        Ok(Plan::Sse(frames)) => wire::script(Framing::Sse, chunks(frames), ms("delayMs"), ms("chunkDelayMs")),
        Ok(Plan::Lines(lines)) => {
            let frames = lines.into_iter().map(|l| (None, l));
            wire::script(Framing::Lines, chunks(frames), ms("delayMs"), ms("chunkDelayMs"))
        }
        Ok(Plan::Script { framing, steps }) => wire::script(framing, steps, ms("delayMs"), ms("chunkDelayMs")),
        Ok(Plan::Live { framing }) => {
            let (sender, commands) = tokio::sync::mpsc::unbounded_channel();
            let id = format!("stream-{}", s.response_ids.fetch_add(1, Ordering::Relaxed));
            s.streams.register(
                id.clone(),
                Open { path: req.path.clone(), scope: req.scope.clone(), stub_id: stub.id.clone(), sender },
            );
            let mut response =
                wire::live(framing, commands, ms("delayMs"), Registration { state: s.clone(), id: id.clone() });
            response.headers_mut().insert("x-mokksy-stream-id", id.parse().expect("ascii id"));
            response
        }
        Err(e) => json_response(500, json!({"error": e})),
    }
}

fn chunks(frames: impl IntoIterator<Item = Frame>) -> Vec<Step> {
    frames.into_iter().map(|frame| Step::Chunk { delay_ms: 0, frame }).collect()
}

const SCOPE_PREFIX: &str = "/__scope/";

/// `/__scope/{id}/v1/x` is a request for `/v1/x` in scope `id`.
fn split_scope(path: &str) -> (Option<&str>, &str) {
    let Some(rest) = path.strip_prefix(SCOPE_PREFIX) else { return (None, path) };
    match rest.find('/') {
        Some(slash) => (Some(&rest[..slash]), &rest[slash..]),
        None => (Some(rest), "/"),
    }
}

fn json_response(status: u16, body: Value) -> Response {
    Response::builder()
        .status(status)
        .header("content-type", "application/json")
        .body(Body::from(body.to_string()))
        .unwrap()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn highlight_colours_keys_values_and_literals() {
        assert_eq!(
            highlight(r#"{"a": 1, "b": "x\"y", "c": null}"#),
            "{\x1b[36m\"a\"\x1b[0m: \x1b[33m1\x1b[0m, \x1b[36m\"b\"\x1b[0m: \x1b[32m\"x\\\"y\"\x1b[0m, \x1b[36m\"c\"\x1b[0m: \x1b[35mnull\x1b[0m}"
        );
    }
}
