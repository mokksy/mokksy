//! Stub storage and request journal. Pure logic: no transport, no I/O.
use crate::matching;
use crate::model::{JournalEntry, Request, Stub};
use std::cmp::Reverse;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, RwLock};

/// The stub chosen for a request.
pub struct Found {
    pub stub: Arc<Stub>,
    /// A stub that ranked the same and lost only by being registered later.
    pub tied_with: Option<Arc<Stub>>,
}

/// Registered stubs. A stub of the request's scope beats a shared one; then the most specific match wins, then the
/// higher priority, then the earliest registered.
#[derive(Default)]
pub struct StubStore {
    // ponytail: RwLock<Vec> scan per request; index by path if thousands of stubs matter.
    stubs: RwLock<Vec<Arc<Stub>>>,
    ids: AtomicU64,
}

impl StubStore {
    /// Stores the stub, assigning an id if it has none; returns the id.
    /// Fails if the id is taken, or a non-blank name is taken in the same scope.
    pub fn add(&self, stub: Stub) -> Result<String, String> {
        self.add_with_history(stub, None)
    }

    /// Also reserves ids referenced by the retained request journal.
    pub fn add_with_history(&self, mut stub: Stub, journal: Option<&Journal>) -> Result<String, String> {
        let mut stubs = self.stubs.write().unwrap();
        let history = journal.map(|j| j.0.read().unwrap());
        let taken = |id: &str| {
            stubs.iter().any(|s| s.id.as_deref() == Some(id))
                || history.as_ref().is_some_and(|entries| entries.iter().any(|e| e.matched_stub.as_deref() == Some(id)))
        };
        let id = match stub.id.clone() {
            Some(id) if id.is_empty() => return Err("stub id must not be empty".into()),
            Some(id) if taken(&id) => {
                return Err(format!("a stub with id '{id}' is already registered or has recorded requests"))
            }
            Some(id) => id,
            // skips numbers a caller already used as an explicit id
            None => loop {
                let id = format!("stub-{}", self.ids.fetch_add(1, Ordering::Relaxed));
                if !taken(&id) {
                    break id;
                }
            },
        };
        stub.id = Some(id.clone());
        if let Some(name) = stub.name.as_deref().filter(|n| !n.trim().is_empty()) {
            if stubs.iter().any(|s| s.name.as_deref() == Some(name) && s.scope == stub.scope) {
                return Err(format!("a stub with name '{name}' is already registered"));
            }
        }
        stubs.push(Arc::new(stub));
        Ok(id)
    }

    /// Snapshot in registration order.
    pub fn all(&self) -> Vec<Arc<Stub>> {
        self.stubs.read().unwrap().clone()
    }

    pub fn remove(&self, id: &str) -> bool {
        self.remove_in_scope(id, None)
    }

    pub fn remove_in_scope(&self, id: &str, scope: Option<&str>) -> bool {
        let mut stubs = self.stubs.write().unwrap();
        let before = stubs.len();
        stubs.retain(|s| s.id.as_deref() != Some(id) || (scope.is_some() && s.scope.as_deref() != scope));
        stubs.len() < before
    }

    /// Removes the stubs of one scope, or all of them.
    pub fn clear(&self, scope: Option<&str>) {
        self.stubs.write().unwrap().retain(|s| scope.is_some() && s.scope.as_deref() != scope);
    }

    /// Best matching stub. `once` stubs are claimed atomically and removed; a lost race falls
    /// through to the next best match. Scoring happens on a snapshot, so no lock is held afterwards.
    pub fn find(&self, req: &Request) -> Option<Found> {
        self.find_and_record(req, None)
    }

    /// Keep the store read lock through journaling so an id cannot be reused between matching and recording.
    pub fn find_and_record(&self, req: &Request, journal: Option<&Journal>) -> Option<Found> {
        let stubs = self.stubs.read().unwrap();
        let mut candidates: Vec<_> = stubs
            .iter()
            .enumerate()
            .filter_map(|(i, st)| {
                let rank = (st.scope.is_some(), matching::score(st, req)?, st.priority);
                Some(((rank, Reverse(i)), st.clone()))
            })
            .collect();
        candidates.sort_by_key(|c| Reverse(c.0));
        let winner = candidates.iter().position(|(_, st)| !st.once || !st.used.swap(true, Ordering::AcqRel));
        if let Some(journal) = journal {
            journal.record(req, winner.and_then(|i| candidates[i].1.id.clone()));
        }
        drop(stubs);
        let winner = winner?;
        let ((rank, _), stub) = &candidates[winner];
        // queued `once` stubs tie on purpose
        let tied_with = candidates.get(winner + 1).filter(|next| !stub.once && next.0 .0 == *rank).map(|n| n.1.clone());
        if stub.once {
            // ponytail: O(n) removal of consumed once-stubs; fine until thousands of stubs
            self.stubs.write().unwrap().retain(|x| !Arc::ptr_eq(x, stub));
        }
        Some(Found { stub: stub.clone(), tied_with })
    }
}

/// Record of every request received, matched or not.
#[derive(Default)]
pub struct Journal(RwLock<Vec<JournalEntry>>);

impl Journal {
    pub fn record(&self, req: &Request, matched_stub: Option<String>) {
        self.0.write().unwrap().push(JournalEntry {
            method: req.method.clone(),
            path: req.path.clone(),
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

    /// How many requests each stub id has served since the journal was last cleared.
    pub fn match_counts(&self) -> std::collections::HashMap<String, u64> {
        let mut counts = std::collections::HashMap::new();
        for id in self.0.read().unwrap().iter().filter_map(|e| e.matched_stub.clone()) {
            *counts.entry(id).or_default() += 1;
        }
        counts
    }
}

#[cfg(test)]
mod tie_tests {
    use super::*;
    use serde_json::{json, Value};

    #[test]
    fn a_tie_is_reported_unless_the_winner_is_once() {
        let store = StubStore::default();
        let add = |once: bool| {
            let stub = json!({"path": "/x", "once": once, "respond": {}});
            store.add(serde_json::from_value(stub).unwrap()).unwrap()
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
        let tied = |store: &StubStore| store.find(&request).unwrap().tied_with.and_then(|s| s.id.clone());

        add(true);
        add(false);
        assert_eq!(tied(&store), None, "a queued once stub ties on purpose");
        let second = add(false);
        assert_eq!(tied(&store), Some(second));
    }
}
