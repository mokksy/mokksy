//! Wire types of the control API (`POST /__mokksy/stubs`).
use regex::Regex;
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::collections::HashMap;
use std::sync::atomic::AtomicBool;

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Stub {
    #[serde(default)]
    pub id: Option<String>,
    /// Human-readable label, unique among registered stubs.
    #[serde(default)]
    pub name: Option<String>,
    #[serde(default)]
    pub method: Option<String>,
    pub path: String,
    /// Treat `path` as a regular expression that must match the whole request path.
    #[serde(default)]
    pub path_is_regex: bool,
    /// Required request headers (case-insensitive name, exact value).
    #[serde(default)]
    pub headers: HashMap<String, String>,
    /// Required query parameters (exact value).
    #[serde(default)]
    pub query: HashMap<String, String>,
    /// Required cookies (exact value).
    #[serde(default)]
    pub cookies: HashMap<String, String>,
    /// Required cookies whose whole value matches a regular expression.
    #[serde(default)]
    pub cookie_patterns: HashMap<String, String>,
    #[serde(default)]
    pub absent_cookies: Vec<String>,
    /// Substrings of the raw body, all must be present.
    #[serde(default)]
    pub body_contains: Vec<String>,
    /// Breaks ties between equally specific stubs; higher wins.
    #[serde(default)]
    pub priority: i64,
    /// Compiled `pathIsRegex` path and `cookiePatterns`, filled by [`Stub::compile`].
    #[serde(skip)]
    pub path_regex: Option<Regex>,
    #[serde(skip)]
    pub cookie_regexes: Vec<(String, Regex)>,
    /// Body matchers, all must hold.
    #[serde(default, rename = "match")]
    pub matchers: Vec<Matcher>,
    /// `{kind, delayMs?, chunkDelayMs?, ...encoder-specific fields}`; `kind` selects a registered encoder.
    pub respond: Value,
    /// Remove-after-match: serves exactly one request (claimed atomically).
    #[serde(default)]
    pub once: bool,
    #[serde(skip)]
    pub used: AtomicBool,
    /// Only requests of this scope match; `None` matches requests of every scope.
    #[serde(skip)]
    pub scope: Option<String>,
}

impl Stub {
    /// Compiles the regular expressions; call once before the stub is stored.
    pub fn compile(&mut self) -> Result<(), String> {
        let anchored = |p: &str| Regex::new(&format!("^(?:{p})$")).map_err(|e| format!("invalid regex '{p}': {e}"));
        self.path_regex = self.path_is_regex.then(|| anchored(&self.path)).transpose()?;
        self.cookie_regexes =
            self.cookie_patterns.iter().map(|(n, p)| Ok((n.clone(), anchored(p)?))).collect::<Result<_, String>>()?;
        Ok(())
    }
}

/// `path` is a JSON pointer extended with `*` (any array element)
/// and `[key=value]` (array elements whose `key` equals `value`).
#[derive(Debug, Deserialize)]
pub struct Matcher {
    pub path: String,
    #[serde(default)]
    pub equals: Option<Value>,
    #[serde(default)]
    pub contains: Option<String>,
    /// Numeric match within `epsilon` (default 1e-6), for values the client sends as 32-bit floats.
    #[serde(default)]
    pub near: Option<f64>,
    #[serde(default)]
    pub epsilon: Option<f64>,
}

/// Transport-neutral view of an incoming request (header names lower-cased).
#[derive(Debug, Clone)]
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

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct JournalEntry {
    pub method: String,
    pub path: String,
    pub headers: HashMap<String, String>,
    pub query: Option<String>,
    pub body: Value,
    pub matched_stub: Option<String>,
    pub scope: Option<String>,
}
