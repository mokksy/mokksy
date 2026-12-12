//! Record of the requests a server received.
use crate::request::{Request, ScopeFilter};
use serde::Serialize;
use serde_json::Value;
use std::collections::HashMap;
use std::sync::RwLock;
use std::time::{SystemTime, UNIX_EPOCH};

/// The stub that met the most conditions of an unmatched request, and the conditions it failed.
#[derive(Debug, Clone, Serialize)]
pub struct ClosestStub {
    pub id: String,
    pub name: Option<String>,
    pub failed: Vec<String>,
}

/// One received request and the stub that served it, if any.
#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct JournalEntry {
    /// HTTP method.
    pub method: String,
    /// Request path.
    pub path: String,
    /// When the request was received, in milliseconds since the Unix epoch.
    pub received_at_ms: u64,
    /// Request headers.
    pub headers: HashMap<String, String>,
    /// Raw query string, if any.
    pub query: Option<String>,
    /// Parsed request body.
    pub body: Value,
    /// Id of the stub that served the request; `None` if unmatched.
    pub matched_stub: Option<String>,
    /// Scope the request belonged to, if any.
    pub scope: Option<String>,
    /// For an unmatched request, the stub that came closest; `None` if none met a condition or the request
    /// was rejected before matching.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub closest_stub: Option<ClosestStub>,
}

/// Record of every request received, matched or not.
#[derive(Default)]
pub(crate) struct Journal(RwLock<Vec<JournalEntry>>);

impl Journal {
    pub fn record(&self, req: &Request, matched_stub: Option<String>, closest_stub: Option<ClosestStub>) {
        self.0.write().unwrap().push(JournalEntry {
            method: req.method.clone(),
            path: req.path.clone(),
            received_at_ms: SystemTime::now().duration_since(UNIX_EPOCH).map_or(0, |d| d.as_millis() as u64),
            headers: req.headers.clone(),
            query: req.query.clone(),
            body: req.body.clone(),
            matched_stub,
            scope: req.scope.clone(),
            closest_stub,
        });
    }

    /// Entries in the scopes the filter admits.
    pub fn all(&self, scope: ScopeFilter) -> Vec<JournalEntry> {
        let in_scope = |e: &&JournalEntry| scope.admits(e.scope.as_deref());
        self.0.read().unwrap().iter().filter(in_scope).cloned().collect()
    }

    /// Clears the scopes the filter admits.
    pub fn clear(&self, scope: ScopeFilter) {
        self.0.write().unwrap().retain(|e| !scope.admits(e.scope.as_deref()));
    }

    /// Whether any retained entry was served by this stub id, or names it as its closest stub.
    pub fn references(&self, id: &str) -> bool {
        let is_id = |s: Option<&str>| s == Some(id);
        self.0
            .read()
            .unwrap()
            .iter()
            .any(|e| is_id(e.matched_stub.as_deref()) || is_id(e.closest_stub.as_ref().map(|c| c.id.as_str())))
    }

    /// How many requests each stub id has served since the journal was last cleared.
    pub fn match_counts(&self) -> HashMap<String, u64> {
        let mut counts = HashMap::new();
        for id in self.0.read().unwrap().iter().filter_map(|e| e.matched_stub.clone()) {
            *counts.entry(id).or_default() += 1;
        }
        counts
    }
}
