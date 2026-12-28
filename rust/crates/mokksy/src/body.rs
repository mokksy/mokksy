//! Turns a request body into the JSON that matchers and the journal see.
use axum::body::{Body, Bytes};
use axum::extract::{DefaultBodyLimit, FromRequest, Multipart, Request};
use mokksy_core::registry::Registry;
use mokksy_core::request::{RawBody, RequestBody};
use serde_json::{json, Map, Value};

/// The body with what matchers see: the configured decoders come first, except for forms, then the standard parsing.
pub(crate) async fn read(registry: &Registry, content_type: &str, bytes: Bytes) -> RequestBody {
    let kind = content_type.to_ascii_lowercase();
    let form = kind.starts_with("application/x-www-form-urlencoded") || kind.starts_with("multipart/");
    let raw = RawBody::from(Vec::from(bytes.clone()));
    let parsed = match raw.text().filter(|_| !form).and_then(|text| registry.decode_body(text)) {
        Some(decoded) => Some(decoded),
        None => parse(content_type, bytes).await,
    };
    RequestBody::new(raw, parsed)
}

/// JSON is taken as is. A URL-encoded form becomes `{name: value}`, a multipart body
/// `{name: value}` for text fields and `{name: {filename, contentType, text, size}}` for files;
/// a repeated name becomes an array. Any other body does not parse.
async fn parse(content_type: &str, bytes: Bytes) -> Option<Value> {
    if let Ok(json) = serde_json::from_slice(&bytes) {
        return Some(json);
    }
    let kind = content_type.to_ascii_lowercase();
    if kind.starts_with("application/x-www-form-urlencoded") {
        let mut form = Map::new();
        for (name, value) in form_urlencoded::parse(&bytes) {
            add(&mut form, name.into_owned(), Value::String(value.into_owned()));
        }
        return Some(Value::Object(form));
    }
    if kind.starts_with("multipart/") {
        return multipart(content_type, bytes).await.map(Value::Object);
    }
    None
}

/// `None` if the body is not well-formed multipart.
async fn multipart(content_type: &str, bytes: Bytes) -> Option<Map<String, Value>> {
    // the extractor only accepts `multipart/form-data`; other subtypes share the syntax
    let boundary = content_type.split_once(';')?.1;
    let mut request = Request::builder()
        .header("content-type", format!("multipart/form-data;{boundary}"))
        .body(Body::from(bytes))
        .ok()?;
    // the size was enforced when the body was read; without this the extractor caps it at 2 MB
    DefaultBodyLimit::disable().apply(&mut request);
    let mut fields = Multipart::from_request(request, &()).await.ok()?;
    let mut parts = Map::new();
    while let Some(field) = fields.next_field().await.ok()? {
        // unnamed parts (`multipart/mixed`) are keyed by position
        let name = field.name().map_or_else(|| parts.len().to_string(), String::from);
        let filename = field.file_name().map(String::from);
        let kind = field.content_type().map(String::from);
        let data = field.bytes().await.ok()?;
        let text = String::from_utf8_lossy(&data);
        let value = match (&filename, &kind) {
            (None, None) => Value::String(text.into_owned()),
            _ => json!({"filename": filename, "contentType": kind, "text": text, "size": data.len()}),
        };
        add(&mut parts, name, value);
    }
    Some(parts)
}

fn add(map: &mut Map<String, Value>, name: String, value: Value) {
    match map.get_mut(&name) {
        None => {
            map.insert(name, value);
        }
        Some(Value::Array(all)) => all.push(value),
        Some(first) => *first = Value::Array(vec![first.take(), value]),
    }
}
