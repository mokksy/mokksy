//! Registered stubs and their ranking. Pure logic: no transport, no I/O.
use crate::matching;
use crate::request::{Request, ScopeFilter};
use crate::stub::Stub;
use std::cmp::Reverse;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, RwLock};

/// The stub chosen for a request.
pub struct Found {
    pub stub: Arc<Stub>,
    /// A stub that ranked the same and lost only by being registered later.
    pub tied_with: Option<Arc<Stub>>,
    /// `seq` of the journal entry of the request or message; set by the engine.
    pub exchange: u64,
}

/// Registered stubs. A stub of the request's scope beats a shared one; then the most specific match wins, then the
/// higher priority, then an exact path over a regex path, then a `once` stub, then the earliest registered.
#[derive(Default)]
pub(crate) struct StubStore {
    // ponytail: RwLock<Vec> scan per request; index by path if thousands of stubs matter.
    stubs: RwLock<Vec<Arc<Stub>>>,
    ids: AtomicU64,
}

impl StubStore {
    /// Stores the stub, assigning an id if it has none; returns the id.
    /// Fails if the id is taken (or `reserved`), or a non-blank name is taken in the same scope.
    pub fn add(&self, mut stub: Stub, reserved: impl Fn(&str) -> bool) -> Result<String, String> {
        let mut stubs = self.stubs.write().unwrap();
        let taken = |id: &str| stubs.iter().any(|s| s.id.as_deref() == Some(id)) || reserved(id);
        let id = match stub.id.clone() {
            Some(id) if id.is_empty() => return Err("stub id must not be empty".into()),
            Some(id) if taken(&id) => {
                return Err(format!(
                    "a stub with id '{id}' is already registered, has recorded requests or has an open stream"
                ))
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

    /// Removes the stub if its scope is admitted.
    pub fn remove_in_scope(&self, id: &str, scope: ScopeFilter) -> Option<Arc<Stub>> {
        let mut stubs = self.stubs.write().unwrap();
        let index = stubs.iter().position(|s| s.id.as_deref() == Some(id) && scope.admits(s.scope.as_deref()))?;
        Some(stubs.remove(index))
    }

    /// Removes the stubs in the scopes the filter admits.
    pub fn clear(&self, scope: ScopeFilter) {
        self.stubs.write().unwrap().retain(|s| !scope.admits(s.scope.as_deref()));
    }

    /// Best matching stub among those for messages, or for HTTP requests. `once` stubs are claimed atomically and
    /// removed; a lost race falls through to the next best match. `record` is called with the winner (or `None`) and all
    /// stubs while the store read lock is still held, so an id cannot be reused between matching and recording.
    pub fn find(
        &self,
        req: &Request,
        message: bool,
        record: impl FnOnce(Option<&Stub>, &[Arc<Stub>]),
    ) -> Option<Found> {
        let stubs = self.stubs.read().unwrap();
        let mut candidates: Vec<_> = stubs
            .iter()
            .enumerate()
            .filter(|(_, st)| st.replies_to_messages == message)
            .filter_map(|(i, st)| {
                let score = matching::score(st, req)?;
                let rank = (st.scope.is_some(), score, st.priority, st.path_regex.is_none(), st.once);
                Some(((rank, Reverse(i)), st.clone()))
            })
            .collect();
        candidates.sort_by_key(|c| Reverse(c.0));
        let winner = candidates.iter().position(|(_, st)| !st.once || !st.used.swap(true, Ordering::AcqRel));
        record(winner.map(|i| &*candidates[i].1), &stubs);
        drop(stubs);
        let winner = winner?;
        let ((rank, _), stub) = &candidates[winner];
        // queued `once` stubs tie on purpose (SRV-62); `once` is part of the rank, so others never tie with one
        let tied_with = (!stub.once)
            .then(|| candidates.get(winner + 1).filter(|next| next.0 .0 == *rank))
            .flatten()
            .map(|n| n.1.clone());
        if stub.once {
            // ponytail: O(n) removal of consumed once-stubs; fine until thousands of stubs
            self.stubs.write().unwrap().retain(|x| !Arc::ptr_eq(x, stub));
        }
        Some(Found { stub: stub.clone(), tied_with, exchange: 0 })
    }
}
