//! Record of the requests a server received.
use crate::matching;
use crate::request::{RawBody, Request, ScopeFilter};
use crate::stub::{compile_matchers, Matcher};
use base64::Engine;
use serde::{Serialize, Serializer};
use serde_json::Value;
use std::collections::{HashMap, VecDeque};
use std::sync::{Arc, RwLock};
use std::time::{SystemTime, UNIX_EPOCH};

/// The stub that met the most conditions of an unmatched request, and the conditions it failed.
#[derive(Debug, Clone, Serialize)]
pub struct ClosestStub {
    pub id: String,
    pub name: Option<String>,
    pub failed: Vec<String>,
}

/// What a journal entry records.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum EventKind {
    /// A request the server received.
    Request,
    /// A webhook about to be sent.
    Webhook,
    /// The status a webhook got back, or why it got none.
    WebhookReply(Result<u16, String>),
    /// Something that happened on the WebSocket with id `stream`, after its handshake, or the end of the HTTP stream
    /// with that id.
    Stream { stream: String, event: StreamEvent },
    /// The reply handed to the HTTP library: its status, and the stream id of a streamed one.
    Response { status: u16, stream: Option<String> },
    /// A frame of the HTTP stream `stream`, with its SSE event name.
    Chunk { stream: String, name: Option<String> },
}

/// What happened on a WebSocket, or, for `Close`, on an HTTP stream too.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum StreamEvent {
    Open,
    /// A message from the client, matched or not.
    Received {
        binary: bool,
    },
    /// A message about to be written.
    Sent {
        binary: bool,
    },
    /// The end of the connection, with the code and reason of the close frame, if there was one. `aborted` when it
    /// ended without a close frame from either side.
    Close {
        status: Option<(u16, String)>,
        aborted: bool,
    },
}

impl EventKind {
    /// The `type` of the entry on the wire.
    pub fn name(&self) -> &'static str {
        match self {
            Self::Request => "request",
            Self::Webhook => "webhook",
            Self::WebhookReply(_) => "webhookReply",
            Self::Stream { event: StreamEvent::Open, .. } => "open",
            Self::Stream { event: StreamEvent::Received { .. }, .. } => "received",
            Self::Stream { event: StreamEvent::Sent { .. }, .. } => "sent",
            Self::Stream { event: StreamEvent::Close { .. }, .. } => "close",
            Self::Response { .. } => "response",
            Self::Chunk { .. } => "chunk",
        }
    }

    /// The status a reply, or a webhook's reply, carried.
    fn status(&self) -> Option<u16> {
        match self {
            Self::Response { status, .. } | Self::WebhookReply(Ok(status)) => Some(*status),
            _ => None,
        }
    }

    /// Whether this records a reply to a request, which a reset of its scope stops.
    fn is_reply(&self) -> bool {
        matches!(
            self,
            Self::Response { .. } | Self::Chunk { .. } | Self::Stream { event: StreamEvent::Close { .. }, .. }
        )
    }

    /// Id of the connection the event happened on.
    fn stream(&self) -> Option<&str> {
        match self {
            Self::Stream { stream, .. } | Self::Chunk { stream, .. } => Some(stream),
            Self::Response { stream, .. } => stream.as_deref(),
            _ => None,
        }
    }
}

/// One request and the stub that served it, if any; or one later event, such as a webhook delivery step.
#[derive(Debug, Clone)]
pub struct Event {
    /// Position in the journal: grows strictly, in the order entries are recorded, and is never reused.
    pub seq: u64,
    /// `seq` of the entry that began the exchange this one belongs to: its own for a request or a webhook.
    pub exchange: u64,
    pub kind: EventKind,
    /// The request as received or sent, shared with the handler that served it.
    pub request: Arc<Request>,
    /// When it was recorded, in milliseconds since the Unix epoch.
    pub timestamp_ms: u64,
    /// Id of the stub that served the request or message, or sent the webhook or reply; `None` if unmatched.
    pub matched_stub: Option<String>,
    /// For an unmatched request or message, the stub that came closest; `None` if none met a condition or the request
    /// was rejected before matching.
    pub closest_stub: Option<ClosestStub>,
    /// Why the body was not kept: `tooLarge` for a body over the size limit.
    pub body_dropped: Option<&'static str>,
}

/// The admin wire form: flat request fields, and the exact body as `bodyText` or `bodyBase64`.
impl Serialize for Event {
    fn serialize<S: Serializer>(&self, serializer: S) -> Result<S::Ok, S::Error> {
        #[derive(Serialize)]
        #[serde(rename_all = "camelCase")]
        struct Wire<'a> {
            seq: u64,
            exchange: u64,
            r#type: &'static str,
            method: &'a str,
            path: &'a str,
            timestamp_ms: u64,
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
            #[serde(skip_serializing_if = "Option::is_none")]
            status: Option<u16>,
            #[serde(skip_serializing_if = "Option::is_none")]
            error: Option<&'a str>,
            #[serde(skip_serializing_if = "Option::is_none")]
            stream: Option<&'a str>,
            #[serde(skip_serializing_if = "Option::is_none")]
            aborted: Option<bool>,
            #[serde(skip_serializing_if = "Option::is_none")]
            code: Option<u16>,
            #[serde(skip_serializing_if = "Option::is_none")]
            reason: Option<&'a str>,
            #[serde(skip_serializing_if = "Option::is_none")]
            binary: Option<bool>,
            #[serde(skip_serializing_if = "Option::is_none")]
            event: Option<&'a str>,
        }
        let (aborted, status) = match &self.kind {
            EventKind::Stream { event: StreamEvent::Close { status, aborted }, .. } => {
                (Some(*aborted), status.as_ref())
            }
            _ => (None, None),
        };
        let (code, reason) = status.map(|(code, reason)| (*code, reason.as_str())).unzip();
        let binary = match &self.kind {
            EventKind::Stream { event: StreamEvent::Received { binary } | StreamEvent::Sent { binary }, .. } => {
                Some(*binary)
            }
            _ => None,
        };
        let error = match &self.kind {
            EventKind::WebhookReply(Err(error)) => Some(error.as_str()),
            _ => None,
        };
        let name = match &self.kind {
            EventKind::Chunk { name, .. } => name.as_deref(),
            _ => None,
        };
        let req = &self.request;
        let (body_text, body_base64) = match req.body.raw() {
            raw if raw.is_empty() => (None, None),
            RawBody::Text(text) => (Some(text.as_str()), None),
            RawBody::Binary(bytes) => (None, Some(base64::engine::general_purpose::STANDARD.encode(bytes))),
        };
        Wire {
            seq: self.seq,
            exchange: self.exchange,
            r#type: self.kind.name(),
            method: &req.method,
            path: &req.path,
            timestamp_ms: self.timestamp_ms,
            headers: &req.headers,
            query: &req.query,
            body: req.value(),
            body_text,
            body_base64,
            body_dropped: self.body_dropped,
            matched_stub: &self.matched_stub,
            scope: &req.scope,
            closest_stub: &self.closest_stub,
            status: self.kind.status(),
            error,
            stream: self.kind.stream(),
            aborted,
            code,
            reason,
            binary,
            event: name,
        }
        .serialize(serializer)
    }
}

impl Event {
    /// Whether this counts towards the matches of its stub.
    fn is_match(&self) -> bool {
        matches!(self.kind, EventKind::Request | EventKind::Stream { event: StreamEvent::Received { .. }, .. })
    }

    /// Whether this is a WebSocket message that no stub served.
    fn is_missed_message(&self) -> bool {
        self.kind != EventKind::Request && self.is_match() && self.matched_stub.is_none()
    }

    /// Whether this is a request that no stub served.
    fn is_miss(&self) -> bool {
        self.kind == EventKind::Request && self.matched_stub.is_none()
    }

    /// Scope the request belonged to, if any.
    pub fn scope(&self) -> Option<&str> {
        self.request.scope.as_deref()
    }

    /// Request bytes this entry keeps alive, as counted against [`JournalLimits::max_bytes`].
    fn size(&self) -> usize {
        let req = &self.request;
        let body = req.body.raw().as_bytes().len();
        // Unparsed text is copied once more when matched or listed.
        // shortcut: a parsed body is estimated at twice its text; measure it if the limit proves loose
        let parsed = match req.body.raw() {
            _ if !req.json().is_null() => 2 * body,
            RawBody::Text(_) => body,
            RawBody::Binary(_) => 0,
        };
        let closest = self.closest_stub.as_ref().map_or(0, |c| {
            c.id.len() + c.name.as_ref().map_or(0, String::len) + c.failed.iter().map(String::len).sum::<usize>()
        });
        let stub = self.matched_stub.as_ref().map_or(0, String::len);
        let scope = req.scope.as_ref().map_or(0, String::len);
        let kind = match &self.kind {
            EventKind::WebhookReply(Err(error)) => error.len(),
            EventKind::Stream { stream, event: StreamEvent::Close { status: Some((_, reason)), .. } } => {
                stream.len() + reason.len()
            }
            EventKind::Chunk { stream, name } => stream.len() + name.as_ref().map_or(0, String::len),
            other => other.stream().map_or(0, str::len),
        };
        let headers: usize = req.headers.iter().map(|(k, v)| k.len() + v.len()).sum();
        let query = req.query.as_ref().map_or(0, String::len);
        // shortcut: counts a request per entry, also where entries share one
        std::mem::size_of::<Self>()
            + std::mem::size_of::<Request>()
            + req.method.len()
            + req.path.len()
            + query
            + scope
            + headers
            + body
            + parsed
            + stub
            + closest
            + kind
    }
}

/// How much the journal keeps before it drops its oldest entries.
///
/// ```
/// let limits = mokksy_core::journal::JournalLimits { max_entries: 1000, ..Default::default() };
/// let engine = mokksy_core::engine::Engine::with_journal_limits(limits);
/// ```
#[derive(Debug, Clone, Copy)]
pub struct JournalLimits {
    pub max_entries: usize,
    /// Estimated bytes kept: the body and its parsed or text copy, the request line, headers, scope, the matched stub's ID and,
    /// for a miss, the closest stub's failed conditions.
    pub max_bytes: usize,
}

impl Default for JournalLimits {
    fn default() -> Self {
        Self { max_entries: 200_000, max_bytes: 64 * 1024 * 1024 }
    }
}

/// Entries are dropped a bucket at a time, this many buckets to a limit.
pub const BUCKETS: usize = 8;

#[derive(Default)]
struct Bucket {
    entries: Vec<Event>,
    bytes: usize,
}

#[derive(Default)]
struct Log {
    buckets: VecDeque<Bucket>,
    len: usize,
    bytes: usize,
    /// Requests and messages served, by stub id and request scope; exact even after their entries are dropped.
    matches: HashMap<(String, Option<String>), u64>,
    /// What was dropped, by request scope.
    dropped: HashMap<Option<String>, Dropped>,
    last_seq: u64,
    reset_all: u64,
    pending_replies: HashMap<Option<String>, PendingReplies>,
}

#[derive(Default)]
struct PendingReplies {
    count: usize,
    reset_at: u64,
}

/// Keeps the reset position of a scope while an HTTP reply can still record events.
pub struct PendingReply {
    log: Arc<RwLock<Log>>,
    scope: Option<String>,
}

impl Drop for PendingReply {
    fn drop(&mut self) {
        let mut log = self.log.write().unwrap();
        let pending = log.pending_replies.get_mut(&self.scope).expect("registered pending reply");
        pending.count -= 1;
        if pending.count == 0 {
            log.pending_replies.remove(&self.scope);
        }
    }
}

#[derive(Default)]
struct Dropped {
    unmatched: u64,
    unmatched_messages: u64,
    /// The highest `seq` dropped.
    through: u64,
}

/// What a query found, with where the journal stood when it was read.
pub struct Events {
    /// The entries that met the filter, oldest first.
    pub entries: Vec<Event>,
    /// The highest `seq` dropped from the queried scopes, if after the filter's `after_seq`.
    pub dropped_through: Option<u64>,
    /// The `seq` of the newest entry recorded in any scope, 0 before the first; a cursor for `after_seq`.
    pub last_seq: u64,
}

/// Which entries to return: every condition must hold.
pub struct EventFilter {
    kind: Option<String>,
    path: Option<String>,
    stub: Option<String>,
    stream: Option<String>,
    exchange: Option<u64>,
    status: Option<u16>,
    after_seq: u64,
    matchers: Vec<Matcher>,
}

impl EventFilter {
    /// Entries after `after_seq` on `path`, served by `stub`, whose request meets every matcher. Fails for an
    /// invalid matcher.
    ///
    /// ```
    /// let filter = mokksy_core::journal::EventFilter::new(Some("/pay".into()), None, 0, Vec::new()).unwrap();
    /// ```
    pub fn new(
        path: Option<String>,
        stub: Option<String>,
        after_seq: u64,
        matchers: Vec<Matcher>,
    ) -> Result<Self, String> {
        Ok(Self {
            kind: None,
            stream: None,
            exchange: None,
            status: None,
            path,
            stub,
            after_seq,
            matchers: compile_matchers(matchers)?,
        })
    }

    /// Only entries whose [`EventKind::name`] is `kind`.
    pub fn of_kind(mut self, kind: impl Into<String>) -> Self {
        self.kind = Some(kind.into());
        self
    }

    /// Only events of the connection with id `stream`.
    pub fn on_stream(mut self, stream: impl Into<String>) -> Self {
        self.stream = Some(stream.into());
        self
    }

    /// Only entries of the exchange that the entry `exchange` began.
    pub fn in_exchange(mut self, exchange: u64) -> Self {
        self.exchange = Some(exchange);
        self
    }

    /// Only replies, of requests and webhooks, with this status.
    pub fn with_status(mut self, status: u16) -> Self {
        self.status = Some(status);
        self
    }

    /// The conditions that are cheap to check, without the matchers.
    fn selects(&self, e: &Event) -> bool {
        e.seq > self.after_seq
            && self.kind.as_ref().is_none_or(|k| k == e.kind.name())
            && self.stream.as_ref().is_none_or(|s| e.kind.stream() == Some(s))
            && self.exchange.is_none_or(|x| e.exchange == x)
            && self.status.is_none_or(|s| e.kind.status() == Some(s))
            && self.path.as_ref().is_none_or(|p| *p == e.request.path)
            && self.stub.as_ref().is_none_or(|s| e.matched_stub.as_ref() == Some(s))
    }
}

/// Record of the requests received, matched or not, within [`JournalLimits`].
#[derive(Default)]
pub(crate) struct Journal {
    log: Arc<RwLock<Log>>,
    limits: JournalLimits,
}

impl Journal {
    pub fn new(limits: JournalLimits) -> Self {
        Self { log: Default::default(), limits }
    }

    pub fn pending_reply(&self, scope: Option<String>) -> PendingReply {
        self.log.write().unwrap().pending_replies.entry(scope.clone()).or_default().count += 1;
        PendingReply { log: self.log.clone(), scope }
    }

    /// Records an entry and returns its `seq`, or `None` if reset suppressed it.
    /// Without `exchange`, the entry begins its own.
    pub fn record(
        &self,
        kind: EventKind,
        exchange: Option<u64>,
        req: &Arc<Request>,
        matched_stub: Option<String>,
        closest_stub: Option<ClosestStub>,
        body_dropped: Option<&'static str>,
    ) -> Option<u64> {
        let mut entry = Event {
            seq: 0,
            exchange: 0,
            kind,
            request: req.clone(),
            timestamp_ms: SystemTime::now().duration_since(UNIX_EPOCH).map_or(0, |d| d.as_millis() as u64),
            matched_stub,
            closest_stub,
            body_dropped,
        };
        let size = entry.size();
        let JournalLimits { max_entries, max_bytes } = self.limits;
        let mut log = self.log.write().unwrap();
        let log = &mut *log;
        if entry.kind.is_reply() {
            let reset = log.pending_replies.get(&entry.request.scope).map_or(0, |p| p.reset_at).max(log.reset_all);
            if exchange.is_some_and(|x| x <= reset) {
                return None;
            }
        }
        // numbered under the lock, so `seq` follows the order entries are kept in
        log.last_seq += 1;
        entry.seq = log.last_seq;
        entry.exchange = exchange.unwrap_or(entry.seq);
        let seq = entry.seq;
        if let Some(id) = entry.matched_stub.as_ref().filter(|_| entry.is_match()) {
            *log.matches.entry((id.clone(), entry.request.scope.clone())).or_default() += 1;
        }
        let full = |b: &Bucket| b.entries.len() >= (max_entries / BUCKETS).max(1) || b.bytes >= max_bytes / BUCKETS;
        if log.buckets.back().is_none_or(full) {
            log.buckets.push_back(Bucket::default());
        }
        let newest = log.buckets.back_mut().expect("just ensured");
        newest.entries.push(entry);
        newest.bytes += size;
        log.len += 1;
        log.bytes += size;
        // the newest bucket stays, so the request just received is always there
        while (log.len > max_entries || log.bytes > max_bytes) && log.buckets.len() > 1 {
            let oldest = log.buckets.pop_front().expect("more than one");
            log.len -= oldest.entries.len();
            log.bytes -= oldest.bytes;
            for e in oldest.entries {
                let dropped = log.dropped.entry(e.request.scope.clone()).or_default();
                dropped.unmatched += u64::from(e.is_miss());
                dropped.unmatched_messages += u64::from(e.is_missed_message());
                dropped.through = e.seq;
            }
        }
        Some(seq)
    }

    /// Retained requests in the scopes the filter admits.
    pub fn requests(&self, scope: ScopeFilter) -> Vec<Event> {
        let log = self.log.read().unwrap();
        let entries = log.buckets.iter().flat_map(|b| &b.entries);
        entries.filter(|e| e.kind == EventKind::Request && scope.admits(e.scope())).cloned().collect()
    }

    /// Clears the scopes the filter admits.
    pub fn clear(&self, scope: ScopeFilter) {
        let mut log = self.log.write().unwrap();
        Self::clear_log(&mut log, scope);
    }

    fn clear_log(log: &mut Log, scope: ScopeFilter) {
        for bucket in &mut log.buckets {
            bucket.entries.retain(|e| !scope.admits(e.scope()));
            bucket.bytes = bucket.entries.iter().map(Event::size).sum();
        }
        log.buckets.retain(|b| !b.entries.is_empty());
        log.len = log.buckets.iter().map(|b| b.entries.len()).sum();
        log.bytes = log.buckets.iter().map(|b| b.bytes).sum();
        log.matches.retain(|(_, s), _| !scope.admits(s.as_deref()));
        log.dropped.retain(|s, _| !scope.admits(s.as_deref()));
    }

    /// Clears like [`Journal::clear`], and records nothing more of the replies to the requests received so far.
    pub fn reset(&self, scope: ScopeFilter) {
        // one guard, so that no late reply can slip in between the two
        let mut log = self.log.write().unwrap();
        Self::clear_log(&mut log, scope);
        let last = log.last_seq;
        if matches!(scope, ScopeFilter::All) {
            log.reset_all = last;
        } else {
            let key = match scope {
                ScopeFilter::Default => None,
                ScopeFilter::Only(id) => Some(id.to_owned()),
                ScopeFilter::All => unreachable!(),
            };
            if let Some(pending) = log.pending_replies.get_mut(&key) {
                pending.reset_at = last;
            }
        }
    }

    /// Whether this stub id served a request or message since the last clear, or a retained entry names it.
    pub fn references(&self, id: &str) -> bool {
        let log = self.log.read().unwrap();
        log.matches.keys().any(|(stub, _)| stub == id)
            || log
                .buckets
                .iter()
                .flat_map(|b| &b.entries)
                .filter(|e| !e.kind.is_reply())
                .any(|e| e.matched_stub.as_deref() == Some(id) || e.closest_stub.as_ref().is_some_and(|c| c.id == id))
    }

    /// How many requests or messages each stub id has served since the journal was last cleared.
    pub fn match_counts(&self) -> HashMap<String, u64> {
        let mut counts = HashMap::new();
        for ((id, _), n) in &self.log.read().unwrap().matches {
            *counts.entry(id.clone()).or_default() += n;
        }
        counts
    }

    /// The retained requests and messages of the admitted scopes that no stub served and that came closest to `closest`.
    pub fn near_misses(&self, closest: &str, scope: ScopeFilter) -> Vec<Event> {
        let log = self.log.read().unwrap();
        let entries = log.buckets.iter().flat_map(|b| &b.entries);
        let near = |e: &&Event| {
            e.is_match() && e.matched_stub.is_none() && e.closest_stub.as_ref().is_some_and(|c| c.id == closest)
        };
        entries.filter(near).filter(|e| scope.admits(e.scope())).cloned().collect()
    }

    /// The retained requests and messages a stub served in the admitted scopes, and how many requests or messages it has served
    /// since they were last cleared, read together.
    pub fn served_by(&self, id: &str, scope: ScopeFilter) -> (Vec<Event>, u64) {
        let log = self.log.read().unwrap();
        let entries = log.buckets.iter().flat_map(|b| &b.entries);
        let entries =
            entries.filter(|e| e.is_match() && scope.admits(e.scope()) && e.matched_stub.as_deref() == Some(id));
        let count = log.matches.iter().filter(|((stub, s), _)| stub == id && scope.admits(s.as_deref()));
        (entries.cloned().collect(), count.map(|(_, n)| n).sum())
    }

    /// The entries of the admitted scopes that meet the filter.
    pub fn query(&self, scope: ScopeFilter, filter: &EventFilter) -> Events {
        let (mut entries, through, last_seq) = {
            let log = self.log.read().unwrap();
            let entries = log.buckets.iter().flat_map(|b| &b.entries);
            let entries: Vec<_> = entries.filter(|e| scope.admits(e.scope()) && filter.selects(e)).cloned().collect();
            let dropped = log.dropped.iter().filter(|(s, _)| scope.admits(s.as_deref()));
            (entries, dropped.map(|(_, d)| d.through).max(), log.last_seq)
        };
        // matched outside the lock, so a slow expression does not hold up recording
        entries.retain(|e| matching::all_hold(&filter.matchers, &e.request));
        Events { entries, dropped_through: through.filter(|seq| *seq > filter.after_seq), last_seq }
    }

    /// How many unmatched requests of the admitted scopes were dropped to keep within the limits.
    pub fn dropped_unmatched(&self, scope: ScopeFilter) -> u64 {
        self.sum_dropped(scope, |d| d.unmatched)
    }

    /// How many unmatched WebSocket messages of the admitted scopes were dropped to keep within the limits.
    pub fn dropped_unmatched_messages(&self, scope: ScopeFilter) -> u64 {
        self.sum_dropped(scope, |d| d.unmatched_messages)
    }

    fn sum_dropped(&self, scope: ScopeFilter, count: fn(&Dropped) -> u64) -> u64 {
        let log = self.log.read().unwrap();
        log.dropped.iter().filter(|(s, _)| scope.admits(s.as_deref())).map(|(_, d)| count(d)).sum()
    }
}

#[cfg(test)]
mod limit_tests {
    use super::*;

    /// What every entry counts for before its own strings.
    const ENTRY: usize = std::mem::size_of::<Event>() + std::mem::size_of::<Request>();

    fn journal(max_entries: usize, max_bytes: usize) -> Journal {
        Journal::new(JournalLimits { max_entries, max_bytes })
    }

    fn request(path: &str, scope: Option<&str>) -> Arc<Request> {
        Arc::new(Request { path: path.into(), scope: scope.map(Into::into), ..Default::default() })
    }

    fn paths(journal: &Journal) -> Vec<String> {
        journal.requests(ScopeFilter::All).iter().map(|e| e.request.path.clone()).collect()
    }

    #[test]
    fn scoped_reset_positions_are_kept_only_for_pending_replies() {
        // [SRV-183]
        let journal = journal(100, 1_000_000);
        let scope = Some("active".to_owned());
        let first = journal.pending_reply(scope.clone());
        let second = journal.pending_reply(scope.clone());
        journal.reset(ScopeFilter::Only("active"));
        journal.reset(ScopeFilter::Only("unused"));
        drop(first);
        assert_eq!(journal.log.read().unwrap().pending_replies.len(), 1);
        drop(second);
        assert!(journal.log.read().unwrap().pending_replies.is_empty());
    }

    #[test]
    fn passing_the_entry_limit_drops_the_oldest_bucket() {
        // [SRV-150]
        let journal = journal(16, usize::MAX);
        for i in 0..17 {
            journal.record(EventKind::Request, None, &request(&i.to_string(), None), None, None, None);
        }
        assert_eq!(paths(&journal), (2..17).map(|i| i.to_string()).collect::<Vec<_>>());
        assert_eq!(journal.dropped_unmatched(ScopeFilter::All), 2);
    }

    #[test]
    fn passing_the_byte_limit_drops_buckets_but_never_the_newest() {
        // [SRV-150]
        let journal = journal(usize::MAX, 2 * ENTRY + 80);
        for path in ["/aaaaaaaaa", "/bbbbbbbbb"] {
            journal.record(EventKind::Request, None, &request(&path.repeat(3), None), None, None, None);
        }
        assert_eq!(paths(&journal).len(), 2);
        journal.record(EventKind::Request, None, &request(&"c".repeat(200), None), None, None, None);
        assert_eq!(paths(&journal), ["c".repeat(200)]);
    }

    #[test]
    fn the_closest_stub_of_a_miss_counts_against_the_byte_limit() {
        // [SRV-150]
        let journal = journal(usize::MAX, 2 * ENTRY + 1000);
        let closest = ClosestStub { id: "s".into(), name: None, failed: vec!["x".repeat(600)] };
        for path in ["/a", "/b"] {
            journal.record(EventKind::Request, None, &request(path, None), None, Some(closest.clone()), None);
        }
        assert_eq!(paths(&journal), ["/b"]);
    }

    #[test]
    fn the_matched_stub_id_counts_against_the_byte_limit() {
        // [SRV-150]
        let journal = journal(usize::MAX, 1000);
        for path in ["/a", "/b"] {
            journal.record(EventKind::Request, None, &request(path, None), Some("s".repeat(600)), None, None);
        }
        assert_eq!(paths(&journal), ["/b"]);
    }

    #[test]
    fn match_counts_and_id_reservation_outlive_dropped_entries_until_cleared() {
        // [SRV-150, SRV-22]
        let journal = journal(8, usize::MAX);
        for _ in 0..3 {
            journal.record(EventKind::Request, None, &request("/x", Some("a")), Some("s".into()), None, None);
        }
        for _ in 0..20 {
            journal.record(EventKind::Request, None, &request("/y", Some("b")), None, None, None);
        }
        assert_eq!(journal.served_by("s", ScopeFilter::All).1, 3);
        assert_eq!(journal.served_by("s", ScopeFilter::Only("b")).1, 0);
        assert!(journal.references("s"));
        assert_eq!(journal.dropped_unmatched(ScopeFilter::Only("a")), 0);

        journal.clear(ScopeFilter::Only("a"));
        assert_eq!(journal.served_by("s", ScopeFilter::All).1, 0);
        assert!(!journal.references("s"));
        assert_eq!(journal.dropped_unmatched(ScopeFilter::All), 12, "scope b keeps its own");
        journal.clear(ScopeFilter::All);
        assert_eq!(journal.dropped_unmatched(ScopeFilter::All), 0);
        assert!(paths(&journal).is_empty());
    }
}
