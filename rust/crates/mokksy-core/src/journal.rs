//! Record of the requests a server received.
use crate::request::{RawBody, Request, ScopeFilter};
use base64::Engine;
use serde::{Serialize, Serializer};
use serde_json::Value;
use std::collections::HashMap;
use std::sync::{Arc, RwLock};
use std::time::{SystemTime, UNIX_EPOCH};

/// The stub that met the most conditions of an unmatched request, and the conditions it failed.
#[derive(Debug, Clone, Serialize)]
pub struct ClosestStub {
    pub id: String,
    pub name: Option<String>,
    pub failed: Vec<String>,
}

/// One received request and the stub that served it, if any.
#[derive(Debug, Clone)]
pub struct JournalEntry {
    /// The request as received, shared with the handler that served it.
    pub request: Arc<Request>,
    /// When the request was received, in milliseconds since the Unix epoch.
    pub received_at_ms: u64,
    /// Id of the stub that served the request; `None` if unmatched.
    pub matched_stub: Option<String>,
    /// For an unmatched request, the stub that came closest; `None` if none met a condition or the request
    /// was rejected before matching.
    pub closest_stub: Option<ClosestStub>,
    /// Why the body was not kept: `tooLarge` for a body over the size limit.
    pub body_dropped: Option<&'static str>,
}

/// The admin wire form: flat request fields, and the exact body as `bodyText` or `bodyBase64`.
impl Serialize for JournalEntry {
    fn serialize<S: Serializer>(&self, serializer: S) -> Result<S::Ok, S::Error> {
        #[derive(Serialize)]
        #[serde(rename_all = "camelCase")]
        struct Wire<'a> {
            method: &'a str,
            path: &'a str,
            received_at_ms: u64,
            headers: &'a HashMap<String, String>,
            query: &'a Option<String>,
            body: &'a Value,
            #[serde(skip_serializing_if = "Option::is_none")]
            body_text: Option<&'a str>,
            #[serde(skip_serializing_if = "Option::is_none")]
            body_base64: Option<String>,
            #[serde(skip_serializing_if = "Option::is_none")]
            body_dropped: Option<&'static str>,
            matched_stub: &'a Option<String>,
            scope: &'a Option<String>,
            #[serde(skip_serializing_if = "Option::is_none")]
            closest_stub: &'a Option<ClosestStub>,
        }
        let req = &self.request;
        let (body_text, body_base64) = match req.body.raw() {
            raw if raw.is_empty() => (None, None),
            RawBody::Text(text) => (Some(text.as_str()), None),
            RawBody::Binary(bytes) => (None, Some(base64::engine::general_purpose::STANDARD.encode(bytes))),
        };
        Wire {
            method: &req.method,
            path: &req.path,
            received_at_ms: self.received_at_ms,
            headers: &req.headers,
            query: &req.query,
            body: req.value(),
            body_text,
            body_base64,
            body_dropped: self.body_dropped,
            matched_stub: &self.matched_stub,
            scope: &req.scope,
            closest_stub: &self.closest_stub,
        }
        .serialize(serializer)
    }
}

impl JournalEntry {
    /// Scope the request belonged to, if any.
    pub fn scope(&self) -> Option<&str> {
        self.request.scope.as_deref()
    }
}

/// Record of every request received, matched or not.
#[derive(Default)]
pub(crate) struct Journal(RwLock<Vec<JournalEntry>>);

impl Journal {
    pub fn record(
        &self,
        req: &Arc<Request>,
        matched_stub: Option<String>,
        closest_stub: Option<ClosestStub>,
        body_dropped: Option<&'static str>,
    ) {
        self.0.write().unwrap().push(JournalEntry {
            request: req.clone(),
            received_at_ms: SystemTime::now().duration_since(UNIX_EPOCH).map_or(0, |d| d.as_millis() as u64),
            matched_stub,
            closest_stub,
            body_dropped,
        });
    }

    /// Entries in the scopes the filter admits.
    pub fn all(&self, scope: ScopeFilter) -> Vec<JournalEntry> {
        let in_scope = |e: &&JournalEntry| scope.admits(e.scope());
        self.0.read().unwrap().iter().filter(in_scope).cloned().collect()
    }

    /// Clears the scopes the filter admits.
    pub fn clear(&self, scope: ScopeFilter) {
        self.0.write().unwrap().retain(|e| !scope.admits(e.scope()));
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
