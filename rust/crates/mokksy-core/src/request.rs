//! Transport-neutral view of an incoming request.
use serde_json::Value;
use std::collections::HashMap;
use std::sync::OnceLock;

/// Which scopes an admin call covers.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub enum ScopeFilter<'a> {
    /// Every scope, and no scope.
    #[default]
    All,
    /// Only what has no scope.
    Default,
    /// Only the scope with this id.
    Only(&'a str),
}

impl ScopeFilter<'_> {
    /// Whether something registered or received in `scope` is covered.
    pub fn admits(&self, scope: Option<&str>) -> bool {
        match self {
            Self::All => true,
            Self::Default => scope.is_none(),
            Self::Only(id) => scope == Some(id),
        }
    }
}

/// An incoming request as the matcher sees it (header names lower-cased).
#[derive(Debug, Clone, Default)]
pub struct Request {
    pub method: String,
    pub path: String,
    pub headers: HashMap<String, String>,
    /// Raw query string, without the `?`.
    pub query: Option<String>,
    pub body: RequestBody,
    /// From a `/__scope/{id}` path prefix, which `path` no longer has.
    pub scope: Option<String>,
    /// Id of the WebSocket a message arrived on or is sent to; `None` for HTTP.
    pub stream: Option<String>,
}

impl Request {
    /// See [`RequestBody::json`].
    pub fn json(&self) -> &Value {
        self.body.json()
    }

    /// See [`RequestBody::value`].
    pub fn value(&self) -> &Value {
        self.body.value()
    }
}

/// A request body exactly as received, with its parsed form. It cannot change once built, so the copy
/// [`RequestBody::value`] caches stays right.
///
/// ```
/// use mokksy_core::request::RequestBody;
/// let body = RequestBody::new(r#"{"n":1}"#, Some(serde_json::json!({"n": 1})));
/// assert_eq!(body.json()["n"], 1);
/// assert_eq!(body.raw().as_bytes(), br#"{"n":1}"#);
/// ```
#[derive(Debug, Clone, Default)]
pub struct RequestBody {
    raw: RawBody,
    parsed: Option<Value>,
    unparsed_value: OnceLock<Value>,
}

impl RequestBody {
    /// `parsed` is the body as JSON, a form or multipart body as an object by field name, or `None`.
    pub fn new(raw: impl Into<RawBody>, parsed: Option<Value>) -> Self {
        Self { raw: raw.into(), parsed, unparsed_value: OnceLock::new() }
    }

    /// The exact bytes, as text when they are UTF-8.
    pub fn raw(&self) -> &RawBody {
        &self.raw
    }

    /// The parsed body, or `null` when it did not parse.
    pub fn json(&self) -> &Value {
        static NULL: Value = Value::Null;
        self.parsed.as_ref().unwrap_or(&NULL)
    }

    /// What JSON matchers and the journal's `body` see: the parsed body, else nonempty text as a string, else `null`.
    /// The string copy is made once, on first use, and only for a body that did not parse.
    pub fn value(&self) -> &Value {
        self.parsed.as_ref().unwrap_or_else(|| {
            self.unparsed_value.get_or_init(|| match &self.raw {
                RawBody::Text(t) if !t.is_empty() => Value::String(t.clone()),
                _ => Value::Null,
            })
        })
    }
}

/// An unparsed text body.
impl From<&str> for RequestBody {
    fn from(text: &str) -> Self {
        Self::new(text, None)
    }
}

/// An unparsed body; takes the buffer without copying.
impl From<Vec<u8>> for RequestBody {
    fn from(bytes: Vec<u8>) -> Self {
        Self::new(bytes, None)
    }
}

/// A request body as received, never decoded lossily: text when it is UTF-8, bytes otherwise.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum RawBody {
    /// A UTF-8 body; the string holds its exact bytes.
    Text(String),
    /// Any other body, kept as is.
    Binary(Vec<u8>),
}

impl RawBody {
    pub fn as_bytes(&self) -> &[u8] {
        match self {
            Self::Text(t) => t.as_bytes(),
            Self::Binary(b) => b,
        }
    }

    /// The body as text; `None` if it is not UTF-8.
    pub fn text(&self) -> Option<&str> {
        match self {
            Self::Text(t) => Some(t),
            Self::Binary(_) => None,
        }
    }

    pub fn is_empty(&self) -> bool {
        self.as_bytes().is_empty()
    }
}

impl Default for RawBody {
    fn default() -> Self {
        Self::Text(String::new())
    }
}

/// Takes the buffer without copying.
impl From<Vec<u8>> for RawBody {
    fn from(bytes: Vec<u8>) -> Self {
        String::from_utf8(bytes).map_or_else(|e| Self::Binary(e.into_bytes()), Self::Text)
    }
}

impl From<&str> for RawBody {
    fn from(text: &str) -> Self {
        Self::Text(text.into())
    }
}

#[cfg(test)]
mod raw_body_tests {
    use super::{RawBody, RequestBody};
    use serde_json::json;

    #[test]
    fn utf8_is_text_and_anything_else_is_bytes() {
        // [SRV-149]
        assert_eq!(RawBody::from(b"caf\xc3\xa9".to_vec()), RawBody::Text("caf\u{e9}".into()));
        assert_eq!(RawBody::from(b"caf\xe9".to_vec()), RawBody::Binary(b"caf\xe9".to_vec()));
        let text = RequestBody::from("hi");
        assert_eq!(text.value(), &json!("hi"));
        assert!(std::ptr::eq(text.value(), text.value()), "the copy is made once");
        assert_eq!(RequestBody::from(vec![0xff]).value(), &json!(null));
        assert_eq!(RequestBody::from("").value(), &json!(null));
        assert_eq!(RequestBody::new("{}", Some(json!({"a": 1}))).value(), &json!({"a": 1}));
    }
}

#[cfg(test)]
mod scope_filter_tests {
    use super::ScopeFilter;

    #[test]
    fn admits_by_scope() {
        // [SRV-103]
        assert!(ScopeFilter::All.admits(None) && ScopeFilter::All.admits(Some("a")));
        assert!(ScopeFilter::Default.admits(None) && !ScopeFilter::Default.admits(Some("a")));
        assert!(ScopeFilter::Only("a").admits(Some("a")));
        assert!(!ScopeFilter::Only("a").admits(Some("b")) && !ScopeFilter::Only("a").admits(None));
    }
}
