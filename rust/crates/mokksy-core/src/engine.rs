//! The mock engine: registered stubs plus the request journal, which share one invariant:
//! a stub id stays reserved while journal history references it, and a match is journaled
//! before the stubs lock is released, so ids cannot be reused between matching and recording.
//! Lock order is always stubs, then journal.
use crate::journal::{Journal, JournalEntry};
use crate::matching::{self, Evaluation};
use crate::request::Request;
use crate::store::StubStore;
use crate::stub::Stub;
use std::collections::HashMap;
use std::sync::Arc;

pub use crate::store::Found;

/// Stubs and journal of one mock server.
#[derive(Default)]
pub struct Engine {
    stubs: StubStore,
    journal: Journal,
}

impl Engine {
    /// Stores the stub, assigning an id if it has none; returns the id.
    /// Fails if the id is taken or still referenced by recorded requests, or a non-blank name is taken in the same scope.
    pub fn register(&self, stub: Stub) -> Result<String, String> {
        self.stubs.add(stub, |id| self.journal.references(id))
    }

    /// Finds the best stub for the request and journals the outcome. `once` stubs are claimed atomically and removed.
    pub fn serve(&self, req: &Request) -> Option<Found> {
        self.stubs.find(req, |winner| self.journal.record(req, winner.and_then(|s| s.id.clone())))
    }

    /// Journals a request that never reached matching (e.g. its body was too large).
    pub fn record_unmatched(&self, req: &Request) {
        self.journal.record(req, None);
    }

    /// Snapshot of the stubs of one scope (or all of them) in registration order.
    pub fn stubs(&self, scope: Option<&str>) -> Vec<Arc<Stub>> {
        let mut stubs = self.stubs.all();
        stubs.retain(|s| scope.is_none() || s.scope.as_deref() == scope);
        stubs
    }

    /// Removes a stub of the given scope (any scope when `None`); false if there was none.
    pub fn remove(&self, id: &str, scope: Option<&str>) -> bool {
        self.stubs.remove_in_scope(id, scope)
    }

    /// Removes the stubs of one scope, or all of them.
    pub fn clear_stubs(&self, scope: Option<&str>) {
        self.stubs.clear(scope);
    }

    /// Forgets the journal of one scope, or all of it.
    pub fn clear_requests(&self, scope: Option<&str>) {
        self.journal.clear(scope);
    }

    /// Clears stubs and journal of one scope, or of everything.
    pub fn reset(&self, scope: Option<&str>) {
        self.stubs.clear(scope);
        self.journal.clear(scope);
    }

    /// Journal entries of one scope, or all of them.
    pub fn requests(&self, scope: Option<&str>) -> Vec<JournalEntry> {
        self.journal.all(scope)
    }

    /// How many requests each stub id has served since the journal was last cleared.
    pub fn match_counts(&self) -> HashMap<String, u64> {
        self.journal.match_counts()
    }

    /// The stub that met the most conditions (at least one) without matching, to explain a miss.
    /// Stubs of other scopes are never offered.
    pub fn closest(&self, req: &Request) -> Option<(Arc<Stub>, Evaluation)> {
        self.stubs
            .all()
            .into_iter()
            .filter(|stub| stub.scope.is_none() || stub.scope == req.scope)
            .map(|stub| (stub.clone(), matching::evaluate(&stub, req)))
            .filter(|(_, e)| e.score > 0 && !e.failed.is_empty())
            .max_by_key(|(_, e)| e.score)
    }
}

#[cfg(test)]
mod tie_tests {
    use super::*;
    use crate::registry::Registry;
    use crate::stub::StubSpec;
    use serde_json::{json, Value};

    #[test]
    fn a_tie_is_reported_unless_the_winner_is_once() {
        let engine = Engine::default();
        let registry = Registry::core();
        let add = |once: bool| {
            let spec: StubSpec =
                serde_json::from_value(json!({"path": "/x", "once": once, "respond": {"kind": "raw"}})).unwrap();
            engine.register(Stub::compile(spec, None, &registry, |_, _| Ok(())).unwrap()).unwrap()
        };
        let request = Request {
            method: "POST".into(),
            path: "/x".into(),
            headers: Default::default(),
            query: None,
            body: Value::Null,
            text: String::new(),
            scope: None,
        };
        let tied = |engine: &Engine| engine.serve(&request).unwrap().tied_with.and_then(|s| s.id.clone());

        add(true);
        add(false);
        assert_eq!(tied(&engine), None, "a queued once stub ties on purpose");
        let second = add(false);
        assert_eq!(tied(&engine), Some(second));
    }

    #[test]
    fn an_exact_path_beats_a_regex_path_without_a_tie() {
        // [SRV-60, SRV-62]
        let engine = Engine::default();
        let registry = Registry::core();
        let add = |path: &str, regex: bool| {
            let spec: StubSpec =
                serde_json::from_value(json!({"path": path, "pathIsRegex": regex, "respond": {"kind": "raw"}}))
                    .unwrap();
            engine.register(Stub::compile(spec, None, &registry, |_, _| Ok(())).unwrap()).unwrap()
        };
        add(".*", true);
        let exact = add("/x", false);
        let request = Request {
            method: "GET".into(),
            path: "/x".into(),
            headers: Default::default(),
            query: None,
            body: Value::Null,
            text: String::new(),
            scope: None,
        };
        let found = engine.serve(&request).unwrap();
        assert_eq!(found.stub.id, Some(exact));
        assert!(found.tied_with.is_none());
    }

    #[test]
    fn a_removed_stub_id_is_reusable_only_after_its_requests_are_cleared() {
        let engine = Engine::default();
        let registry = Registry::core();
        let stub = || {
            let spec: StubSpec =
                serde_json::from_value(json!({"id": "X", "path": "/x", "respond": {"kind": "raw"}})).unwrap();
            Stub::compile(spec, None, &registry, |_, _| Ok(())).unwrap()
        };
        let request = Request {
            method: "GET".into(),
            path: "/x".into(),
            headers: Default::default(),
            query: None,
            body: Value::Null,
            text: String::new(),
            scope: None,
        };

        engine.register(stub()).unwrap();
        assert!(engine.serve(&request).is_some());
        assert!(engine.remove("X", None));
        assert!(engine.register(stub()).is_err(), "journal still references X");
        engine.clear_requests(None);
        assert!(engine.register(stub()).is_ok());
    }
}
