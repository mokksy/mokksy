//! Open live streams and WebSockets: connections held by stubs, fed through the admin API.
use crate::registration::{check_step, Transport};
use crate::stream::socket::Connection;
use mokksy_core::plan::Step;
use mokksy_core::request::ScopeFilter;
use std::collections::BTreeMap;
use std::sync::{Arc, Mutex};
use tokio::sync::{mpsc, oneshot, OwnedSemaphorePermit, Semaphore};

/// How many live commands may wait for one connection's writer.
const MAX_PENDING_COMMANDS: usize = 10_000;
/// The payload of those commands may add up to this many times the request body limit.
pub(crate) const PENDING_BYTES_PER_BODY_LIMIT: usize = 16;

/// A live command waiting for the writer; the room it takes is free again once it is dropped.
pub(crate) struct Command {
    pub step: Step,
    _room: (OwnedSemaphorePermit, OwnedSemaphorePermit),
}

/// Why a live command was not queued.
pub(crate) enum Refused {
    /// The stream is unknown or its client has gone away.
    NotOpen,
    /// Its kind has no form for the step.
    Invalid(String),
    /// Too much already waits for the writer.
    Full(String),
}

/// The bytes of a step that wait in memory.
fn payload(step: &Step) -> usize {
    match step {
        Step::Chunk { frame, .. } => {
            let text = |field: &Option<String>| field.as_ref().map_or(0, String::len);
            text(&frame.event) + text(&frame.id) + frame.data.len()
        }
        Step::Raw { data, .. } | Step::Comment { data, .. } => data.len(),
        Step::Close { status, .. } => status.as_ref().map_or(0, |(_, reason)| reason.len()),
        Step::Abort { .. } => 0,
    }
}

struct Open {
    path: String,
    scope: Option<String>,
    stub_id: Option<String>,
    _close_on_drop: oneshot::Sender<()>,
    /// Queues a live command; `false` once the connection is gone.
    command: Box<dyn Fn(Command) -> bool + Send>,
    /// Room left for waiting commands, by number and by payload bytes.
    count: Arc<Semaphore>,
    bytes: Arc<Semaphore>,
    transport: Transport,
    /// Set for a WebSocket, to journal what happens on it.
    socket: Option<Arc<Connection>>,
}

/// One entry of the listing.
pub(crate) struct Listed {
    pub id: String,
    pub path: String,
    pub stub_id: Option<String>,
    pub websocket: bool,
}

/// The connections whose task has not ended, by id.
#[derive(Default)]
struct Connections {
    open: BTreeMap<String, Open>,
    /// The scopes of those closed here with their journal kept, which may still record what they did.
    closing: BTreeMap<String, Option<String>>,
}

pub(crate) struct Streams {
    connections: Mutex<Connections>,
    /// Payload bytes of the commands that may wait for one connection.
    max_pending_bytes: usize,
}

impl Streams {
    pub fn new(max_pending_bytes: usize) -> Self {
        let max_pending_bytes = max_pending_bytes.min(Semaphore::MAX_PERMITS);
        Self { connections: Default::default(), max_pending_bytes }
    }

    /// Returns the queue the connection plays from, which live commands join, and what resolves when it is closed here.
    pub fn register<T: From<Command> + Send + 'static>(
        &self,
        id: String,
        path: String,
        scope: Option<String>,
        stub_id: Option<String>,
        transport: Transport,
        socket: Option<Arc<Connection>>,
    ) -> (mpsc::UnboundedSender<T>, mpsc::UnboundedReceiver<T>, oneshot::Receiver<()>) {
        let (sender, queued) = mpsc::unbounded_channel();
        let (close_on_drop, closed) = oneshot::channel();
        let commands = sender.clone();
        let command = Box::new(move |command: Command| commands.send(command.into()).is_ok());
        let count = Arc::new(Semaphore::new(MAX_PENDING_COMMANDS));
        let bytes = Arc::new(Semaphore::new(self.max_pending_bytes));
        let open =
            Open { path, scope, stub_id, _close_on_drop: close_on_drop, command, count, bytes, transport, socket };
        self.connections.lock().unwrap().open.insert(id, open);
        (sender, queued, closed)
    }

    /// Removes a stream that ended by itself. `ended` runs under the registry lock, only if the stream was still a
    /// registered WebSocket, so what it records cannot slip past a removal or reset.
    pub fn remove(&self, id: &str, ended: impl FnOnce(&Connection)) {
        let mut connections = self.connections.lock().unwrap();
        connections.closing.remove(id);
        if let Some(socket) = connections.open.remove(id).and_then(|o| o.socket) {
            ended(&socket);
        }
    }

    /// Runs `f` under the registry lock if the stream is still open; `false` if it is not.
    pub fn while_open(&self, id: &str, f: impl FnOnce()) -> bool {
        let connections = self.connections.lock().unwrap();
        let found = connections.open.contains_key(id);
        if found {
            f();
        }
        found
    }

    /// Runs `record`, for something that did happen on a connection, unless a reset of its scope has cleared its
    /// journal. `false` if the connection is no longer open.
    pub fn record(&self, id: &str, record: impl FnOnce()) -> bool {
        let connections = self.connections.lock().unwrap();
        let found = connections.open.contains_key(id);
        if found || connections.closing.contains_key(id) {
            record();
        }
        found
    }

    /// Ends the open streams in the admitted scopes, before their journal is cleared: they record nothing more.
    pub fn reset(&self, scope: ScopeFilter) {
        let mut connections = self.connections.lock().unwrap();
        connections.open.retain(|_, o| !scope.admits(o.scope.as_deref()));
        connections.closing.retain(|_, closing| !scope.admits(closing.as_deref()));
    }

    /// Ends the open streams in the admitted scopes and discards queued commands. Returns the WebSockets among them.
    pub fn close(&self, scope: ScopeFilter) -> Vec<Arc<Connection>> {
        self.close_where(|o| scope.admits(o.scope.as_deref()))
    }

    /// Ends the open streams of one stub, like [`Streams::close`].
    pub fn close_stub(&self, stub_id: &str) -> Vec<Arc<Connection>> {
        self.close_where(|o| o.stub_id.as_deref() == Some(stub_id))
    }

    fn close_where(&self, ends: impl Fn(&Open) -> bool) -> Vec<Arc<Connection>> {
        let mut sockets = Vec::new();
        let mut connections = self.connections.lock().unwrap();
        let Connections { open, closing } = &mut *connections;
        open.retain(|id, o| {
            let end = ends(o);
            if end {
                sockets.extend(o.socket.clone());
                closing.insert(id.clone(), o.scope.clone());
            }
            !end
        });
        sockets
    }

    /// The open streams in opening order, optionally only those of the admitted scopes or one path.
    pub fn list(&self, scope: ScopeFilter, path: Option<&str>) -> Vec<Listed> {
        let mut listed: Vec<_> = self
            .connections
            .lock()
            .unwrap()
            .open
            .iter()
            .filter(|(_, o)| scope.admits(o.scope.as_deref()))
            .filter(|(_, o)| path.is_none_or(|p| o.path == p))
            .map(|(id, o)| Listed {
                id: id.clone(),
                path: o.path.clone(),
                stub_id: o.stub_id.clone(),
                websocket: o.socket.is_some(),
            })
            .collect();
        // ids are `stream-{n}` with `n` growing, so a shorter one is older
        listed.sort_by_key(|l| l.id.len());
        listed
    }

    /// Whether a stream the stub `stub_id` opened is still open.
    pub fn holds(&self, stub_id: &str) -> bool {
        self.connections.lock().unwrap().open.values().any(|o| o.stub_id.as_deref() == Some(stub_id))
    }

    /// Queues a live command, which the writer takes after what is queued before it.
    pub fn send(&self, id: &str, step: Step) -> Result<(), Refused> {
        let connections = self.connections.lock().unwrap();
        let Some(o) = connections.open.get(id) else { return Err(Refused::NotOpen) };
        check_step(o.transport, &step).map_err(Refused::Invalid)?;
        let full = || {
            let bytes = self.max_pending_bytes;
            Refused::Full(format!("pending commands are limited to {MAX_PENDING_COMMANDS} commands and {bytes} bytes"))
        };
        let count = o.count.clone().try_acquire_owned().map_err(|_| full())?;
        let size = u32::try_from(payload(&step)).map_err(|_| full())?;
        let bytes = o.bytes.clone().try_acquire_many_owned(size).map_err(|_| full())?;
        (o.command)(Command { step, _room: (count, bytes) }).then_some(()).ok_or(Refused::NotOpen)
    }
}

/// Removes the stream from the registry when the response body, or the socket task, is dropped.
pub(crate) struct Registration {
    pub state: Arc<crate::State>,
    pub id: String,
}

impl Drop for Registration {
    fn drop(&mut self) {
        // still registered only if the connection went away without saying how
        self.state.streams.remove(&self.id, |socket| socket.closed(&self.state.engine, None, true));
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn what_happened_on_a_removed_connection_is_recorded_until_its_scope_is_reset() {
        // [SRV-160, SRV-175]
        let streams = Streams::new(0);
        let (id, scope) = ("stream-0", Some("blue".to_owned()));
        let stub = Some("stub".into());
        let _open = streams.register::<Command>(id.into(), "/live".into(), scope, stub, Transport::Sse, None);
        let mut recorded = 0;
        // stub removal keeps the journal, and so does the reset of another scope
        streams.close_stub("stub");
        streams.reset(ScopeFilter::Only("red"));
        assert!(!streams.record(id, || recorded += 1));
        assert_eq!(recorded, 1);
        streams.reset(ScopeFilter::Only("blue"));
        assert!(!streams.record(id, || recorded += 1));
        assert_eq!(recorded, 1);
    }

    #[test]
    fn an_ended_stream_is_forgotten() {
        // [SRV-175]
        let streams = Streams::new(0);
        let _open = streams.register::<Command>("stream-0".into(), "/live".into(), None, None, Transport::Sse, None);
        streams.close(ScopeFilter::All);
        streams.remove("stream-0", |_| {});
        assert!(!streams.record("stream-0", || panic!("recorded")));
    }
}
