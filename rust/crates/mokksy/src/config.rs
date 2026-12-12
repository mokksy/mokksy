//! YAML (or JSON) stub file. Each entry of `stubs` is either a stub in the admin API `Stub` format (it has
//! `respond`), or a legacy entry (it has `response`; deprecated, it cannot use provider kinds, `match`, `priority`
//! or `once`). File stubs are never scoped.
use crate::{registration, State};
use serde::Deserialize;
use serde_json::{json, Value};
use std::collections::HashMap;

#[derive(Deserialize)]
struct File {
    #[serde(default)]
    stubs: Vec<serde_yaml::Value>,
}

#[derive(Deserialize)]
struct Entry {
    name: Option<String>,
    method: Option<String>,
    path: String,
    #[serde(default, rename = "match")]
    matching: Matching,
    response: Reply,
}

#[derive(Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
struct Matching {
    body_contains: Vec<String>,
    headers: HashMap<String, String>,
    cookies: HashMap<String, String>,
    cookie_patterns: HashMap<String, String>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Reply {
    #[serde(default, rename = "type")]
    kind: Kind,
    body: Option<String>,
    status: Option<u16>,
    #[serde(default)]
    headers: HashMap<String, String>,
    #[serde(default)]
    delay_ms: u64,
    #[serde(default)]
    chunks: Vec<String>,
    #[serde(default)]
    delay_between_chunks_ms: u64,
    content_type: Option<String>,
}

#[derive(Deserialize, Default, PartialEq)]
#[serde(rename_all = "lowercase")]
enum Kind {
    #[default]
    Plain,
    Sse,
    Stream,
}

const METHODS: [&str; 7] = ["GET", "POST", "PUT", "DELETE", "PATCH", "HEAD", "OPTIONS"];

/// Registers every stub of the file; stops at the first invalid one.
pub(crate) fn load(state: &State, yaml: &str) -> Result<(), String> {
    let file: File = serde_yaml::from_str(yaml).map_err(|e| e.to_string())?;
    for (i, mut value) in file.stubs.into_iter().enumerate() {
        value.apply_merge().map_err(|e| format!("stubs[{i}]: {e}"))?;
        let label = value.get("name").and_then(|n| n.as_str()).map_or_else(|| format!("stubs[{i}]"), String::from);
        let stub = match (value.get("respond").is_some(), value.get("response").is_some()) {
            (true, false) => serde_yaml::from_value(value).map_err(|e| format!("{label}: {e}"))?,
            (false, true) => {
                let entry = serde_yaml::from_value(value).map_err(|e| format!("{label}: {e}"))?;
                let stub = to_stub(entry).map_err(|e| format!("{label}: {e}"))?;
                serde_json::from_value(stub).map_err(|e| format!("{label}: {e}"))?
            }
            _ => return Err(format!("{label}: needs `respond` (API stub) or `response` (legacy)")),
        };
        registration::register(state, stub, None).map_err(|e| format!("{label}: {e}"))?;
    }
    Ok(())
}

fn to_stub(e: Entry) -> Result<Value, String> {
    let method = e.method.as_deref().unwrap_or("GET").to_uppercase();
    if !METHODS.contains(&method.as_str()) {
        return Err(format!("unknown HTTP method '{method}'. Valid methods: {}", METHODS.join(", ")));
    }
    if e.path.trim().is_empty() {
        return Err("'path' must not be blank".into());
    }
    let r = e.response;
    if r.kind != Kind::Plain && r.chunks.is_empty() {
        return Err("a streaming response requires at least one chunk".into());
    }
    if r.kind != Kind::Plain && r.status.is_some_and(|s| s != 200) {
        return Err("a streaming response is always 200; remove 'status'".into());
    }
    let mut headers = r.headers;
    let has_content_type = headers.keys().any(|k| k.eq_ignore_ascii_case("content-type"));
    let default_content_type =
        (r.kind == Kind::Stream && !has_content_type).then(|| "text/event-stream; charset=UTF-8".to_string());
    if let Some(content_type) = r.content_type.or(default_content_type) {
        headers.retain(|k, _| !k.eq_ignore_ascii_case("content-type"));
        headers.insert("content-type".into(), content_type);
    }
    let mut respond = match r.kind {
        Kind::Plain => json!({"kind": "raw", "status": r.status.unwrap_or(200), "body": r.body}),
        Kind::Sse => {
            let frames: Vec<_> = r.chunks.iter().map(|c| json!({"data": c})).collect();
            json!({"kind": "sse", "frames": frames})
        }
        Kind::Stream => {
            let steps: Vec<_> = r.chunks.iter().map(|c| json!({"chunk": c})).collect();
            json!({"kind": "stream", "framing": "raw", "steps": steps})
        }
    };
    respond["delayMs"] = json!(r.delay_ms);
    respond["chunkDelayMs"] = json!(r.delay_between_chunks_ms);
    respond["headers"] = json!(headers);
    let m = e.matching;
    Ok(json!({
        "name": e.name, "method": method, "path": e.path, "headers": m.headers, "cookies": m.cookies,
        "cookiePatterns": m.cookie_patterns, "bodyContains": m.body_contains, "respond": respond
    }))
}
