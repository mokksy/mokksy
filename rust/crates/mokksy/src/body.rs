//! Turns a request body into the JSON that matchers and the journal see.
use axum::body::{Body, Bytes};
use axum::extract::{DefaultBodyLimit, FromRequest, Multipart, Request};
use serde_json::{json, Map, Value};

/// JSON is taken as is. A URL-encoded form becomes `{name: value}`, a multipart body
/// `{name: value}` for text fields and `{name: {filename, contentType, text, size}}` for files;
/// a repeated name becomes an array. Any other body is a string.
pub(crate) async fn parse(content_type: &str, bytes: Bytes) -> Value {
    if let Ok(json) = serde_json::from_slice(&bytes) {
        return json;
    }
    let kind = content_type.to_ascii_lowercase();
    if kind.starts_with("application/x-www-form-urlencoded") {
        let mut form = Map::new();
        for (name, value) in form_urlencoded::parse(&bytes) {
            add(&mut form, name.into_owned(), Value::String(value.into_owned()));
        }
        return Value::Object(form);
    }
    if kind.starts_with("multipart/") {
        if let Some(parts) = multipart(content_type, bytes.clone()).await {
            return Value::Object(parts);
        }
    }
    match bytes.is_empty() {
        true => Value::Null,
        false => Value::String(String::from_utf8_lossy(&bytes).into_owned()),
    }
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
