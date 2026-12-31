//! The mock engine: registered stubs plus the request journal, which share one invariant:
//! a stub id stays reserved while journal history references it, and a match is journaled
//! before the stubs lock is released, so ids cannot be reused between matching and recording.
//! Lock order is always stubs, then journal.
use crate::journal::{
    ClosestStub, Event, EventFilter, EventKind, Events, Journal, JournalLimits, PendingReply, StreamEvent,
};
use crate::matching;
use crate::request::{Request, ScopeFilter};
use crate::store::StubStore;
use crate::stub::Stub;
use std::collections::HashMap;
use std::sync::Arc;

pub use crate::store::Found;

/// A request or message that no stub served.
#[derive(Debug)]
pub struct Miss {
    /// The stub that came closest, if any met a condition.
    pub closest: Option<ClosestStub>,
    /// `seq` of its journal entry.
    pub exchange: u64,
}

/// Stubs and journal of one mock server.
#[derive(Default)]
pub struct Engine {
    stubs: StubStore,
    journal: Journal,
}

impl Engine {
    /// An engine whose journal keeps within `limits`; [`Engine::default`] uses [`JournalLimits::default`].
    pub fn with_journal_limits(limits: JournalLimits) -> Self {
        Self { stubs: Default::default(), journal: Journal::new(limits) }
    }

    /// Stores the stub, assigning an id if it has none; returns the id.
    /// Fails if the id is taken or still referenced by recorded requests, or a non-blank name is taken in the same scope.
    pub fn register(&self, stub: Stub) -> Result<String, String> {
        self.register_reserving(stub, |_| false)
    }

    /// Like [`register`](Self::register), also treating the ids `held` accepts as taken, such as those of open
    /// streams.
    pub fn register_reserving(&self, stub: Stub, held: impl Fn(&str) -> bool) -> Result<String, String> {
        self.stubs.add(stub, |id| held(id) || self.journal.references(id))
    }

    /// Finds the best stub for the HTTP request and journals the outcome. `once` stubs are claimed atomically and
    /// removed. A miss carries the closest stub, which is journaled too.
    pub fn serve(&self, req: &Arc<Request>) -> Result<Found, Miss> {
        self.find(req, false, EventKind::Request, None)
    }

    /// Like [`Engine::serve`], for a message of the WebSocket `stream`: `req` is the handshake with the message as its
    /// body, matched against the stubs that reply to messages and journaled as `received`; `binary` says which kind of
    /// frame carried it. `exchange` is that of the handshake ([`Found::exchange`]).
    pub fn serve_message(
        &self,
        req: &Arc<Request>,
        stream: String,
        binary: bool,
        exchange: u64,
    ) -> Result<Found, Miss> {
        self.find(req, true, EventKind::Stream { stream, event: StreamEvent::Received { binary } }, Some(exchange))
    }

    fn find(&self, req: &Arc<Request>, message: bool, kind: EventKind, exchange: Option<u64>) -> Result<Found, Miss> {
        let mut miss = None;
        let mut seq = 0;
        let found = self.stubs.find(req, message, |winner, all| {
            if winner.is_none() {
                miss = closest(all, req, message);
            }
            let id = winner.and_then(|s| s.id.clone());
            seq = self
                .journal
                .record(kind, exchange, req, id, miss.clone(), None)
                .expect("request and received events are always recorded");
        });
        found
            .map(|found| Found { exchange: exchange.unwrap_or(seq), ..found })
            .ok_or(Miss { closest: miss, exchange: exchange.unwrap_or(seq) })
    }

    /// Keeps a scope's reset position until the HTTP reply is sent or dropped.
    /// Call while establishing the request's journal entry, before a reset can clear it.
    pub fn pending_reply(&self, scope: Option<String>) -> PendingReply {
        self.journal.pending_reply(scope)
    }

    /// Journals, as unmatched, a request whose body was over the size limit and was not kept.
    pub fn record_too_large(&self, req: &Arc<Request>) -> u64 {
        self.journal
            .record(EventKind::Request, None, req, None, None, Some("tooLarge"))
            .expect("request events are always recorded")
    }

    /// Journals an event that is not a request, such as a reply, a webhook delivery step or a WebSocket message: `req`
    /// holds what the entry shows of a request and body, and `stub` is the stub it belongs to, `None` for the reply to an
    /// unmatched request. Returns the entry's `seq`, or `None` when reset suppresses a `response`, `chunk` or `close`.
    /// Without `exchange`, the entry begins its own. `body_dropped` says why `req` holds no body.
    pub fn record_event(
        &self,
        req: &Arc<Request>,
        stub: Option<&Stub>,
        kind: EventKind,
        exchange: Option<u64>,
        body_dropped: Option<&'static str>,
    ) -> Option<u64> {
        self.journal.record(kind, exchange, req, stub.and_then(|s| s.id.clone()), None, body_dropped)
    }

    /// Snapshot of the stubs in the admitted scopes, in registration order.
    pub fn stubs(&self, scope: ScopeFilter) -> Vec<Arc<Stub>> {
        let mut stubs = self.stubs.all();
        stubs.retain(|s| scope.admits(s.scope.as_deref()));
        stubs
    }

    /// Removes a stub in the admitted scopes; false if there was none.
    pub fn remove(&self, id: &str, scope: ScopeFilter) -> bool {
        self.take_stub(id, scope).is_some()
    }

    /// Removes and returns the registered instance in the admitted scopes.
    pub fn take_stub(&self, id: &str, scope: ScopeFilter) -> Option<Arc<Stub>> {
        self.stubs.remove_in_scope(id, scope)
    }

    /// Removes the stubs in the admitted scopes.
    pub fn clear_stubs(&self, scope: ScopeFilter) {
        self.stubs.clear(scope);
    }

    /// Forgets the journal of the admitted scopes.
    pub fn clear_requests(&self, scope: ScopeFilter) {
        self.journal.clear(scope);
    }

    /// Clears stubs and journal of the admitted scopes.
    pub fn reset(&self, scope: ScopeFilter) {
        self.stubs.clear(scope);
        self.journal.reset(scope);
    }

    /// Journal entries of the admitted scopes.
    pub fn requests(&self, scope: ScopeFilter) -> Vec<Event> {
        self.journal.requests(scope)
    }

    /// Journal entries of the admitted scopes that meet the filter.
    pub fn events(&self, scope: ScopeFilter, filter: &EventFilter) -> Events {
        self.journal.query(scope, filter)
    }

    /// How many requests or messages each stub id has served since the journal was last cleared.
    pub fn match_counts(&self) -> HashMap<String, u64> {
        self.journal.match_counts()
    }

    /// The unmatched requests and messages of the admitted scopes that came closest to the stub `closest`.
    pub fn near_misses(&self, closest: &str, scope: ScopeFilter) -> Vec<Event> {
        self.journal.near_misses(closest, scope)
    }

    /// The retained requests and messages a stub served in the admitted scopes, and how many it has served since
    /// they were last cleared.
    pub fn served_by(&self, id: &str, scope: ScopeFilter) -> (Vec<Event>, u64) {
        self.journal.served_by(id, scope)
    }

    /// How many unmatched requests of the admitted scopes the journal dropped to keep within its limits.
    pub fn dropped_unmatched(&self, scope: ScopeFilter) -> u64 {
        self.journal.dropped_unmatched(scope)
    }

    /// How many unmatched WebSocket messages of the admitted scopes the journal dropped.
    pub fn dropped_unmatched_messages(&self, scope: ScopeFilter) -> u64 {
        self.journal.dropped_unmatched_messages(scope)
    }
}

/// The stub that met the most conditions (at least one) without matching, to explain a miss.
/// Stubs of other scopes, or for the other kind of traffic, are never offered.
fn closest(stubs: &[Arc<Stub>], req: &Request, message: bool) -> Option<ClosestStub> {
    let (stub, e) = stubs
        .iter()
        .filter(|stub| stub.replies_to_messages == message && (stub.scope.is_none() || stub.scope == req.scope))
        .map(|stub| (stub, matching::evaluate(stub, req)))
        .filter(|(_, e)| e.score > 0 && !e.failed.is_empty())
        .max_by_key(|(_, e)| e.score)?;
    Some(ClosestStub { id: stub.id.clone().unwrap_or_default(), name: stub.name.clone(), failed: e.failed })
}

#[cfg(test)]
mod tie_tests {
    use super::*;
    use crate::registry::Registry;
    use crate::stub::StubSpec;
    use serde_json::json;

    #[test]
    fn recording_a_reply_after_reset_does_not_return_another_events_sequence() {
        // [SRV-183]
        let engine = Engine::default();
        let a = Arc::new(Request { path: "/a".into(), scope: Some("one".into()), ..Default::default() });
        let b = Arc::new(Request { path: "/b".into(), ..Default::default() });
        let _pending = engine.pending_reply(a.scope.clone());
        let exchange = engine.serve(&a).err().unwrap().exchange;
        engine.reset(ScopeFilter::Only("one"));
        let other = engine.serve(&b).err().unwrap().exchange;

        let response = EventKind::Response { status: 404, stream: None };
        assert_eq!(engine.record_event(&a, None, response.clone(), Some(exchange), None), None);
        assert_eq!(engine.record_event(&b, None, response, Some(other), None), Some(other + 1));
    }

    #[test]
    fn a_tie_is_reported_unless_the_winner_is_once() {
        let engine = Engine::default();
        let registry = Registry::core();
        let add = |once: bool| {
            let spec: StubSpec =
                serde_json::from_value(json!({"path": "/x", "once": once, "reply": {"kind": "raw"}})).unwrap();
            engine.register(Stub::compile(spec, None, &registry, |_, _| Ok(())).unwrap()).unwrap()
        };
        let request = Arc::new(Request { method: "POST".into(), path: "/x".into(), ..Default::default() });
        let tied = |engine: &Engine| engine.serve(&request).unwrap().tied_with.and_then(|s| s.id.clone());

        add(true);
        add(false);
        assert_eq!(tied(&engine), None, "a queued once stub ties on purpose");
        let second = add(false);
        assert_eq!(tied(&engine), Some(second));
    }

    #[test]
    fn a_once_stub_wins_a_full_tie_whatever_the_registration_order() {
        // [SRV-186, SRV-62]
        let engine = Engine::default();
        let registry = Registry::core();
        let add = |id: &str, once: bool, priority: i32| {
            let spec: StubSpec = serde_json::from_value(
                json!({"id": id, "path": "/x", "once": once, "priority": priority, "reply": {"kind": "raw"}}),
            )
            .unwrap();
            engine.register(Stub::compile(spec, None, &registry, |_, _| Ok(())).unwrap()).unwrap()
        };
        let request = Arc::new(Request { method: "POST".into(), path: "/x".into(), ..Default::default() });
        let serve = || {
            let found = engine.serve(&request).unwrap();
            (found.stub.id.clone().unwrap(), found.tied_with.and_then(|s| s.id.clone()))
        };

        add("fallback", false, 0);
        add("first", true, 0);
        add("second", true, 0);
        add("low", true, -1);
        // queued once stubs keep their registration order, and none of them ties with the fallback
        assert_eq!(serve(), ("first".into(), None));
        assert_eq!(serve(), ("second".into(), None));
        // priority still beats `once`
        assert_eq!(serve(), ("fallback".into(), None));
    }

    #[test]
    fn an_exact_path_beats_a_regex_path_without_a_tie() {
        // [SRV-60, SRV-62]
        let engine = Engine::default();
        let registry = Registry::core();
        let add = |path: &str, regex: bool| {
            let spec: StubSpec =
                serde_json::from_value(json!({"path": path, "pathIsRegex": regex, "reply": {"kind": "raw"}})).unwrap();
            engine.register(Stub::compile(spec, None, &registry, |_, _| Ok(())).unwrap()).unwrap()
        };
        add(".*", true);
        let exact = add("/x", false);
        let request = Arc::new(Request { method: "GET".into(), path: "/x".into(), ..Default::default() });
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
                serde_json::from_value(json!({"id": "X", "path": "/x", "reply": {"kind": "raw"}})).unwrap();
            Stub::compile(spec, None, &registry, |_, _| Ok(())).unwrap()
        };
        let request = Arc::new(Request { method: "GET".into(), path: "/x".into(), ..Default::default() });

        engine.register(stub()).unwrap();
        assert!(engine.serve(&request).is_ok());
        assert!(engine.remove("X", ScopeFilter::All));
        assert!(engine.register(stub()).is_err(), "journal still references X");
        engine.clear_requests(ScopeFilter::All);
        assert!(engine.register(stub()).is_ok());
    }

    #[test]
    fn a_stub_id_named_as_closest_is_reserved_until_the_journal_is_cleared() {
        // [SRV-143]
        let engine = Engine::default();
        let registry = Registry::core();
        let stub = || {
            let spec: StubSpec =
                serde_json::from_value(json!({"id": "X", "method": "POST", "path": "/x", "reply": {"kind": "raw"}}))
                    .unwrap();
            Stub::compile(spec, None, &registry, |_, _| Ok(())).unwrap()
        };
        let near_miss = Arc::new(Request { method: "GET".into(), path: "/x".into(), ..Default::default() });

        engine.register(stub()).unwrap();
        assert_eq!(engine.serve(&near_miss).err().and_then(|miss| miss.closest).unwrap().id, "X");
        assert!(engine.remove("X", ScopeFilter::All));
        assert!(engine.register(stub()).is_err(), "journal still names X as closest");
        engine.clear_requests(ScopeFilter::All);
        assert!(engine.register(stub()).is_ok());
    }
}
