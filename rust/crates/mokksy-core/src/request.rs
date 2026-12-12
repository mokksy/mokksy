//! Transport-neutral view of an incoming request.
use serde_json::Value;
use std::collections::HashMap;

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
    /// Parsed body: JSON as is, forms as an object by field name, other text as a string.
    pub body: Value,
    /// The body as text (lossy for binary content).
    pub text: String,
    /// From a `/__scope/{id}` path prefix, which `path` no longer has.
    pub scope: Option<String>,
}

#[cfg(test)]
mod scope_filter_tests {
    use super::ScopeFilter;

    #[test]
    fn admits_by_scope() {
        // [SRV-103, SRV-141]
        assert!(ScopeFilter::All.admits(None) && ScopeFilter::All.admits(Some("a")));
        assert!(ScopeFilter::Default.admits(None) && !ScopeFilter::Default.admits(Some("a")));
        assert!(ScopeFilter::Only("a").admits(Some("a")));
        assert!(!ScopeFilter::Only("a").admits(Some("b")) && !ScopeFilter::Only("a").admits(None));
    }
}
