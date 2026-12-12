//! Open live streams: connections held by `kind: "live"` stubs, fed through the admin API.
use crate::stream::wire::Command;
use mokksy_core::request::ScopeFilter;
use std::collections::BTreeMap;
use std::sync::{Arc, Mutex};
use tokio::sync::{mpsc, oneshot};

struct Open {
    path: String,
    scope: Option<String>,
    stub_id: Option<String>,
    _close_on_drop: oneshot::Sender<()>,
    sender: mpsc::UnboundedSender<Command>,
}

#[derive(Default)]
pub(crate) struct Streams {
    open: Mutex<BTreeMap<String, Open>>,
}

impl Streams {
    pub fn register(
        &self,
        id: String,
        path: String,
        scope: Option<String>,
        stub_id: Option<String>,
    ) -> (mpsc::UnboundedReceiver<Command>, oneshot::Receiver<()>) {
        let (sender, commands) = mpsc::unbounded_channel();
        let (close_on_drop, closed) = oneshot::channel();
        let open = Open { path, scope, stub_id, _close_on_drop: close_on_drop, sender };
        self.open.lock().unwrap().insert(id, open);
        (commands, closed)
    }

    pub fn remove(&self, id: &str) {
        self.open.lock().unwrap().remove(id);
    }

    /// Ends the open streams in the admitted scopes and discards queued commands.
    pub fn close(&self, scope: ScopeFilter) {
        self.open.lock().unwrap().retain(|_, o| !scope.admits(o.scope.as_deref()));
    }

    /// Ends the open streams of one stub.
    pub fn close_stub(&self, stub_id: &str) {
        self.open.lock().unwrap().retain(|_, o| o.stub_id.as_deref() != Some(stub_id));
    }

    /// `(id, path, stub id)` of the open streams, optionally only those of the admitted scopes or one path.
    pub fn list(&self, scope: ScopeFilter, path: Option<&str>) -> Vec<(String, String, Option<String>)> {
        self.open
            .lock()
            .unwrap()
            .iter()
            .filter(|(_, o)| scope.admits(o.scope.as_deref()))
            .filter(|(_, o)| path.is_none_or(|p| o.path == p))
            .map(|(id, o)| (id.clone(), o.path.clone(), o.stub_id.clone()))
            .collect()
    }

    /// `false` when the stream is unknown or its client has gone away.
    pub fn send(&self, id: &str, command: Command) -> bool {
        self.open.lock().unwrap().get(id).is_some_and(|o| o.sender.send(command).is_ok())
    }
}

/// Removes the stream from the registry when the response body is dropped.
pub(crate) struct Registration {
    pub state: Arc<crate::State>,
    pub id: String,
}

impl Drop for Registration {
    fn drop(&mut self) {
        self.state.streams.remove(&self.id);
    }
}
