//! Record of the requests a server received.
use crate::request::Request;
use serde::Serialize;
use serde_json::Value;
use std::collections::HashMap;
use std::sync::RwLock;
use std::time::{SystemTime, UNIX_EPOCH};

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
}

/// Record of every request received, matched or not.
#[derive(Default)]
pub(crate) struct Journal(RwLock<Vec<JournalEntry>>);

impl Journal {
    pub fn record(&self, req: &Request, matched_stub: Option<String>) {
        self.0.write().unwrap().push(JournalEntry {
            method: req.method.clone(),
            path: req.path.clone(),
            received_at_ms: SystemTime::now().duration_since(UNIX_EPOCH).map_or(0, |d| d.as_millis() as u64),
            headers: req.headers.clone(),
            query: req.query.clone(),
            body: req.body.clone(),
            matched_stub,
            scope: req.scope.clone(),
        });
    }

    /// Entries of one scope, or all of them.
    pub fn all(&self, scope: Option<&str>) -> Vec<JournalEntry> {
        let in_scope = |e: &&JournalEntry| scope.is_none() || e.scope.as_deref() == scope;
        self.0.read().unwrap().iter().filter(in_scope).cloned().collect()
    }

    /// Clears one scope, or everything.
    pub fn clear(&self, scope: Option<&str>) {
        self.0.write().unwrap().retain(|e| scope.is_some() && e.scope.as_deref() != scope);
    }

    /// Whether any retained entry was served by this stub id.
    pub fn references(&self, id: &str) -> bool {
        self.0.read().unwrap().iter().any(|e| e.matched_stub.as_deref() == Some(id))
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
