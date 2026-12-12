//! Open live streams: connections held by `kind: "live"` stubs, fed through the admin API.
use crate::stream::wire::Command;
use std::collections::BTreeMap;
use std::sync::{Arc, Mutex};
use tokio::sync::mpsc::UnboundedSender;

pub(crate) struct Open {
    pub path: String,
    pub scope: Option<String>,
    pub stub_id: Option<String>,
    pub sender: UnboundedSender<Command>,
}

#[derive(Default)]
pub(crate) struct Streams {
    open: Mutex<BTreeMap<String, Open>>,
}

impl Streams {
    pub fn register(&self, id: String, open: Open) {
        self.open.lock().unwrap().insert(id, open);
    }

    pub fn remove(&self, id: &str) {
        self.open.lock().unwrap().remove(id);
    }

    /// Ends the open streams of `scope` (all when `None`): dropping the sender ends the body cleanly.
    pub fn close(&self, scope: Option<&str>) {
        self.open.lock().unwrap().retain(|_, o| scope.is_some() && o.scope.as_deref() != scope);
    }

    /// Ends the open streams of one stub.
    pub fn close_stub(&self, stub_id: &str) {
        self.open.lock().unwrap().retain(|_, o| o.stub_id.as_deref() != Some(stub_id));
    }

    /// `(id, path, stub id)` of the open streams, optionally only those of one scope or path.
    pub fn list(&self, scope: Option<&str>, path: Option<&str>) -> Vec<(String, String, Option<String>)> {
        self.open
            .lock()
            .unwrap()
            .iter()
            .filter(|(_, o)| scope.is_none() || o.scope.as_deref() == scope)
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
