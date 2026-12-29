//! Stubs: the wire description ([`StubSpec`]) and the validated, ready-to-match runtime object ([`Stub`]).
use crate::builtin::payload_of;
use crate::plan::Plan;
use crate::registry::{Encoder, Registry};
use regex::Regex;
use serde::Deserialize;
use serde_json::Value;
use std::collections::HashMap;
use std::sync::atomic::AtomicBool;

/// A stub as described by a client (`POST /__mokksy/stubs`); turn it into a [`Stub`] with [`Stub::compile`].
#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct StubSpec {
    #[serde(default)]
    pub id: Option<String>,
    /// Human-readable label, unique within its scope.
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
    /// Body matchers, all must hold.
    #[serde(default, rename = "match")]
    pub matchers: Vec<Matcher>,
    /// `{kind, delayMs?, chunkDelayMs?, ...encoder-specific fields}`; `kind` selects a registered encoder.
    pub respond: Value,
    /// Remove-after-match: serves exactly one request (claimed atomically).
    #[serde(default)]
    pub once: bool,
    /// Webhooks the transport sends after matching a request.
    #[serde(default)]
    pub then: Vec<WebhookSpec>,
    /// Whether to journal the reply's body and chunks; unset follows the server.
    #[serde(default)]
    pub record_response: Option<bool>,
}

/// A step of `then`: `{action: "webhook", url, method?, headers?, data?, dataBase64?, delayMs?}`.
#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct WebhookSpec {
    pub action: Action,
    pub url: String,
    #[serde(default)]
    pub method: Option<String>,
    #[serde(default)]
    pub headers: HashMap<String, String>,
    /// A string is sent as is, anything else as JSON; `null` counts as absent.
    #[serde(default)]
    pub data: Option<Value>,
    #[serde(default)]
    pub data_base64: Option<Value>,
    #[serde(default)]
    pub delay_ms: u64,
}

/// What a `then` step does.
#[derive(Debug, Clone, Copy, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum Action {
    Webhook,
}

/// A webhook ready to send; the transport checks `url`, `method` and `headers`.
#[derive(Debug)]
pub struct Webhook {
    pub url: String,
    pub method: String,
    pub headers: HashMap<String, String>,
    pub body: Vec<u8>,
    pub delay_ms: u64,
}

impl TryFrom<WebhookSpec> for Webhook {
    type Error = String;

    fn try_from(spec: WebhookSpec) -> Result<Self, String> {
        let body = payload_of(spec.data.as_ref(), spec.data_base64.as_ref())?;
        let method = spec.method.unwrap_or_else(|| "POST".into());
        Ok(Self { url: spec.url, method, headers: spec.headers, body, delay_ms: spec.delay_ms })
    }
}

/// A validated stub: regular expressions compiled, `respond.kind` resolved to its encoder.
#[derive(Debug)]
pub struct Stub {
    pub id: Option<String>,
    pub name: Option<String>,
    pub method: Option<String>,
    pub path: String,
    pub headers: HashMap<String, String>,
    pub query: HashMap<String, String>,
    pub cookies: HashMap<String, String>,
    pub absent_cookies: Vec<String>,
    pub body_contains: Vec<String>,
    pub priority: i64,
    pub matchers: Vec<Matcher>,
    pub respond: Value,
    pub once: bool,
    pub then: Vec<Webhook>,
    /// Whether to journal the reply's body and chunks; `None` follows the server.
    pub record_response: Option<bool>,
    /// Only requests of this scope match; `None` matches requests of every scope.
    pub scope: Option<String>,
    /// Compiled `pathIsRegex` path.
    pub path_regex: Option<Regex>,
    /// Compiled `cookiePatterns`.
    pub cookie_regexes: Vec<(String, Regex)>,
    /// Set when a `once` stub has been claimed by a request.
    pub(crate) used: AtomicBool,
    /// The encoder `respond.kind` names.
    pub encoder: Encoder,
    /// Whether the dry run returned a [`Plan::Reply`]: the stub matches WebSocket messages instead of HTTP requests.
    pub replies_to_messages: bool,
}

impl Stub {
    /// Validates `spec` and builds the stub, failing with a message fit for the client.
    ///
    /// Checks, in order: `respond.kind` is registered; its fields are well-formed; the encoder
    /// accepts the spec (a dry run, so missing fields fail now instead of as a 500 at request time);
    /// `validate` accepts the dry-run [`Plan`] and the `respond` object (for transport-specific
    /// checks; its error is reported like the other `respond` errors); matchers are meaningful;
    /// regular expressions compile.
    pub fn compile(
        spec: StubSpec,
        scope: Option<String>,
        registry: &Registry,
        validate: impl FnOnce(&Plan, &Value) -> Result<(), String>,
    ) -> Result<Self, String> {
        let kind = spec.respond.get("kind").and_then(Value::as_str).unwrap_or("").to_owned();
        let encoder = registry.get(&kind).ok_or_else(|| format!("unknown respond.kind '{kind}'"))?;
        let replies_to_messages = registry
            .check_fields(&kind, &spec.respond)
            .and_then(|()| encoder(&spec.respond, &Default::default(), 0))
            .and_then(|plan| validate(&plan, &spec.respond).map(|()| matches!(plan, Plan::Reply { .. })))
            .map_err(|e| format!("invalid respond for '{kind}': {e}"))?;
        let matchers = compile_matchers(spec.matchers)?;
        let then = spec.then.into_iter().map(Webhook::try_from).collect::<Result<_, _>>()?;
        let path_regex = spec.path_is_regex.then(|| whole_regex(&spec.path)).transpose()?;
        let cookie_regexes = spec
            .cookie_patterns
            .iter()
            .map(|(n, p)| Ok((n.clone(), whole_regex(p)?)))
            .collect::<Result<_, String>>()?;
        Ok(Self {
            id: spec.id,
            name: spec.name,
            method: spec.method,
            path: spec.path,
            headers: spec.headers,
            query: spec.query,
            cookies: spec.cookies,
            absent_cookies: spec.absent_cookies,
            body_contains: spec.body_contains,
            priority: spec.priority,
            matchers,
            respond: spec.respond,
            once: spec.once,
            then,
            record_response: spec.record_response,
            scope,
            path_regex,
            cookie_regexes,
            used: AtomicBool::new(false),
            encoder,
            replies_to_messages,
        })
    }
}

/// `path` is a JSON pointer into the body extended with `*` (any array element) and `[key=value]` (array elements
/// whose `key` equals `value`), `**` (the value and all its descendants) and `{a,b}` (the keys `a` and `b`), or `header:<name>`, `query:<name>`, `cookie:<name>`, `path`, `method` or `text` (the raw body).
#[derive(Debug, Deserialize)]
pub struct Matcher {
    pub path: String,
    #[serde(default)]
    pub equals: Option<Value>,
    #[serde(default, rename = "equalsOrMissing")]
    pub equals_or_missing: Option<Value>,
    #[serde(default)]
    pub contains: Option<String>,
    /// Numeric match within `epsilon` (default 1e-6), for values the client sends as 32-bit floats.
    #[serde(default)]
    pub near: Option<f64>,
    #[serde(default)]
    pub epsilon: Option<f64>,
    /// Regular expression over the whole string value; on bytes, so `text` can match a body that is not UTF-8.
    #[serde(default)]
    pub matches: Option<String>,
    #[serde(skip)]
    pub regex: Option<regex::bytes::Regex>,
}

/// Validates matchers and compiles their regular expressions.
pub(crate) fn compile_matchers(mut matchers: Vec<Matcher>) -> Result<Vec<Matcher>, String> {
    matchers.iter().try_for_each(check_matcher)?;
    for m in &mut matchers {
        m.regex = m.matches.as_deref().map(|p| whole(p, regex::bytes::Regex::new)).transpose()?;
    }
    Ok(matchers)
}

fn whole_regex(pattern: &str) -> Result<Regex, String> {
    whole(pattern, Regex::new)
}

/// Compiles `pattern` anchored to the whole input.
fn whole<R>(pattern: &str, new: impl Fn(&str) -> Result<R, regex::Error>) -> Result<R, String> {
    let error = |e| format!("invalid regex '{pattern}': {e}");
    // Validate the original pattern so it cannot close or balance the enclosing group.
    new(pattern).map_err(error)?;
    new(&format!(r"\A(?:{pattern})\z"))
        .or_else(|_| {
            // End a trailing comment in verbose mode before closing the group.
            new(&format!("\\A(?:{pattern}\n)\\z"))
        })
        .map_err(error)
}

/// Validates a matcher's target and conditions.
fn check_matcher(m: &Matcher) -> Result<(), String> {
    if crate::matching::target(&m.path).is_none() {
        return Err(format!(
            "matcher path '{}' must be empty, start with '/', or be header:<name>, query:<name>, cookie:<name>, path, method or text",
            m.path
        ));
    }
    let others = m.equals.is_some() || m.contains.is_some() || m.matches.is_some() || m.near.is_some();
    if m.equals_or_missing.is_some() && others {
        return Err(format!("matcher '{}' must use `equalsOrMissing` on its own", m.path));
    }
    if !others && m.equals_or_missing.is_none() {
        return Err(format!("matcher '{}' needs `equals`, `equalsOrMissing`, `contains`, `matches` or `near`", m.path));
    }
    Ok(())
}
