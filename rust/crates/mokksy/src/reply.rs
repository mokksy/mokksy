//! Journals what a mock request got back: its `response`, and the `chunk`s and `close` of a streamed reply.
use crate::{body, Shared};
use axum::body::Bytes;
use futures_util::FutureExt;
use mokksy_core::journal::{EventKind, PendingReply, StreamEvent};
use mokksy_core::plan::ByteFrame;
use mokksy_core::request::{Request, RequestBody};
use mokksy_core::stub::Stub;
use std::sync::Arc;

/// The reply to one journaled request.
pub(crate) struct Reply {
    state: Shared,
    request: Arc<Request>,
    stub: Option<Arc<Stub>>,
    /// `seq` of the request's entry.
    exchange: u64,
    /// Whether bodies and chunks are kept.
    capture: bool,
    _pending: PendingReply,
}

impl Reply {
    pub fn new(state: &Shared, request: &Arc<Request>, stub: Option<&Arc<Stub>>, exchange: u64) -> Self {
        let capture = stub.and_then(|s| s.record_response).unwrap_or(state.journal_responses);
        let pending = state.engine.pending_reply(request.scope.clone());
        Self {
            state: state.clone(),
            request: request.clone(),
            stub: stub.cloned(),
            exchange,
            capture,
            _pending: pending,
        }
    }

    /// `seq` of the request's entry.
    pub fn exchange(&self) -> u64 {
        self.exchange
    }

    /// Records a buffered reply.
    pub fn buffered(&self, status: u16, content_type: &str, body: &Bytes) {
        let kind = EventKind::Response { status, stream: None };
        if !self.capture {
            self.record(kind, RequestBody::default(), Some("notRecorded"));
        } else if body.len() > self.state.max_body_bytes {
            self.record(kind, RequestBody::default(), Some("tooLarge"));
        } else {
            self.record(kind, self.read(content_type, body.clone()), None);
        }
    }

    /// Records the head of a streamed reply and returns what records the rest of it. `length` is the `content-length`
    /// the stub set, after which the client reads no more.
    pub fn streamed(self, status: u16, stream: String, length: Option<u64>) -> Recorder {
        let kind = EventKind::Response { status, stream: Some(stream.clone()) };
        self.record(kind, RequestBody::default(), None);
        Recorder { reply: self, stream, length, sent: 0, ended: false }
    }

    /// Records the head of a reply that has no body, such as to `HEAD`.
    pub fn bodiless(&self, status: u16) {
        self.record(EventKind::Response { status, stream: None }, RequestBody::default(), None);
    }

    fn read(&self, content_type: &str, bytes: Bytes) -> RequestBody {
        // only reading a body from the network waits, and this one is in memory
        body::read(&self.state.registry, content_type, bytes).now_or_never().expect("a body in memory is ready")
    }

    fn record(&self, kind: EventKind, body: RequestBody, dropped: Option<&'static str>) {
        let Request { method, path, scope, .. } = &*self.request;
        let (method, path, scope) = (method.clone(), path.clone(), scope.clone());
        let entry = Arc::new(Request { method, path, scope, body, ..Default::default() });
        self.state.engine.record_event(&entry, self.stub.as_deref(), kind, Some(self.exchange), dropped);
    }
}

/// Records the chunks and the end of a streamed reply. Dropped before [`Recorder::end`], the reply was aborted.
pub(crate) struct Recorder {
    reply: Reply,
    stream: String,
    length: Option<u64>,
    sent: u64,
    ended: bool,
}

impl Recorder {
    /// Whether [`Recorder::chunk`] needs the frames.
    pub fn captures(&self) -> bool {
        self.reply.capture
    }

    /// A frame the HTTP library takes, `wire` bytes long on the wire; `kept` is it without its framing.
    pub fn chunk(&mut self, kept: Option<ByteFrame>, wire: usize) {
        self.sent += wire as u64;
        let Some(ByteFrame { event: name, data, .. }) = kept else { return };
        let kind = EventKind::Chunk { stream: self.stream.clone(), name };
        if data.len() > self.reply.state.max_body_bytes {
            self.reply.record(kind, RequestBody::default(), Some("tooLarge"));
        } else {
            self.reply.record(kind, self.reply.read("", data.into()), None);
        }
    }

    /// Records `close`, once; a reply short of its `content-length` is aborted whatever ended it.
    pub fn end(&mut self, aborted: bool) {
        if !std::mem::replace(&mut self.ended, true) {
            let aborted = aborted || self.length.is_some_and(|length| self.sent < length);
            let event = StreamEvent::Close { status: None, aborted };
            let kind = EventKind::Stream { stream: self.stream.clone(), event };
            self.reply.record(kind, RequestBody::default(), None);
        }
    }
}

impl Drop for Recorder {
    fn drop(&mut self) {
        // the library stops reading once it has the `content-length`, which is not an abort
        self.end(self.length.is_none_or(|length| self.sent < length));
    }
}
