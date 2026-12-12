//! Transport-neutral view of an incoming request.
use serde_json::Value;
use std::collections::HashMap;

/// An incoming request as the matcher sees it (header names lower-cased).
#[derive(Debug, Clone, Default)]
pub struct Request {
    pub method: String,
    pub path: String,
    pub headers: HashMap<String, String>,
    /// Raw query string, without the `?`.
    pub query: Option<String>,
    /// Parsed body: JSON as is, forms as an object by field name, other text as a string.
    pub body: Value,
    /// The body as text (lossy for binary content).
    pub text: String,
    /// From a `/__scope/{id}` path prefix, which `path` no longer has.
    pub scope: Option<String>,
}
