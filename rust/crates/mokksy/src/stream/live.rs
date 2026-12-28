//! Open live streams and WebSockets: connections held by stubs, fed through the admin API.
use crate::registration::check_step;
use crate::stream::socket::Connection;
use mokksy_core::plan::Step;
use mokksy_core::request::ScopeFilter;
use std::collections::BTreeMap;
use std::sync::{Arc, Mutex};
use tokio::sync::{mpsc, oneshot};

struct Open {
    path: String,
    scope: Option<String>,
    stub_id: Option<String>,
    _close_on_drop: oneshot::Sender<()>,
    /// Queues a live command; `false` once the connection is gone.
    command: Box<dyn Fn(Step) -> bool + Send>,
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

#[derive(Default)]
pub(crate) struct Streams {
    open: Mutex<BTreeMap<String, Open>>,
}

impl Streams {
    /// Returns the queue the connection plays from, which live commands join, and what resolves when it is closed here.
    pub fn register<T: From<Step> + Send + 'static>(
        &self,
        id: String,
        path: String,
        scope: Option<String>,
        stub_id: Option<String>,
        socket: Option<Arc<Connection>>,
    ) -> (mpsc::UnboundedSender<T>, mpsc::UnboundedReceiver<T>, oneshot::Receiver<()>) {
        let (sender, queued) = mpsc::unbounded_channel();
        let (close_on_drop, closed) = oneshot::channel();
        let commands = sender.clone();
        let command = Box::new(move |step: Step| commands.send(step.into()).is_ok());
        let open = Open { path, scope, stub_id, _close_on_drop: close_on_drop, command, socket };
        self.open.lock().unwrap().insert(id, open);
        (sender, queued, closed)
    }

    /// Removes a stream that ended by itself. `ended` runs under the registry lock, only if the stream was still a
    /// registered WebSocket, so what it records cannot slip past a removal or reset.
    pub fn remove(&self, id: &str, ended: impl FnOnce(&Connection)) {
        let mut open = self.open.lock().unwrap();
        if let Some(socket) = open.remove(id).and_then(|o| o.socket) {
            ended(&socket);
        }
    }

    /// Runs `f` under the registry lock if the stream is still open; `false` if it is not.
    pub fn while_open(&self, id: &str, f: impl FnOnce()) -> bool {
        let open = self.open.lock().unwrap();
        let found = open.contains_key(id);
        if found {
            f();
        }
        found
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
        self.open.lock().unwrap().retain(|_, o| {
            let end = ends(o);
            if end {
                sockets.extend(o.socket.clone());
            }
            !end
        });
        sockets
    }

    /// The open streams in opening order, optionally only those of the admitted scopes or one path.
    pub fn list(&self, scope: ScopeFilter, path: Option<&str>) -> Vec<Listed> {
        let mut listed: Vec<_> = self
            .open
            .lock()
            .unwrap()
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
        self.open.lock().unwrap().values().any(|o| o.stub_id.as_deref() == Some(stub_id))
    }

    /// `Ok(false)` when the stream is unknown or its client has gone away; `Err` when its kind has no form for `step`.
    pub fn send(&self, id: &str, step: Step) -> Result<bool, String> {
        let open = self.open.lock().unwrap();
        let Some(o) = open.get(id) else { return Ok(false) };
        check_step(o.socket.is_some(), &step)?;
        Ok((o.command)(step))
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
        self.state.streams.remove(&self.id, |socket| socket.closed(&self.state.engine, None));
    }
}
