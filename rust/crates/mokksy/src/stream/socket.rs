//! WebSockets held by `websocket` stubs: one task per socket, which plays the `open` steps, answers messages with the
//! stubs for them, takes live commands and journals what happens.
use crate::registration::Transport;
use crate::stream::live::{Command, Registration};
use crate::{body, log, mock, webhook, Shared};
use axum::body::Bytes;
use axum::extract::ws::{CloseFrame, Message, WebSocket, WebSocketUpgrade};
use axum::response::Response;
use futures_util::stream::{SplitSink, SplitStream};
use futures_util::{SinkExt, Stream, StreamExt};
use mokksy_core::engine::{Engine, Found};
use mokksy_core::journal::{EventKind, StreamEvent};
use mokksy_core::plan::{ByteFrame, Plan, Step};
use mokksy_core::request::Request;
use mokksy_core::stub::Stub;
use std::error::Error as _;
use std::future::pending;
use std::pin::pin;
use std::sync::{Arc, Mutex};
use std::time::Duration;
use tokio::sync::{mpsc, oneshot, OwnedSemaphorePermit, Semaphore};
use tokio::task::yield_now;
use tokio::time::{sleep, timeout};
use tungstenite::Error;

/// The code of a socket the server ends on reset or stub removal.
const GOING_AWAY: u16 = 1001;
const TOO_BIG: u16 = 1009;
const TOO_MANY_PENDING: u16 = 1008;
const STUB_FAILED: u16 = 1011;
/// How many replies may wait behind the one being played.
const MAX_PENDING_REPLIES: usize = 32;
/// How long a close frame may take to go out and be answered.
const CLOSE_TIMEOUT: Duration = Duration::from_secs(1);

/// What the journal needs to know of one socket.
pub(crate) struct Connection {
    id: String,
    /// The handshake, which every event carries.
    request: Arc<Request>,
    /// The `seq` of the handshake, which every event of the connection belongs to.
    exchange: u64,
    stub: Arc<Stub>,
    phase: Mutex<Phase>,
}

/// What the journal says of a connection.
#[derive(Default, PartialEq)]
enum Phase {
    #[default]
    Upgrading,
    Open,
    Closed,
}

impl Connection {
    fn record(&self, engine: &Engine, request: &Arc<Request>, stub: &Stub, event: StreamEvent) {
        let kind = EventKind::Stream { stream: self.id.clone(), event };
        engine.record_event(request, Some(stub), kind, Some(self.exchange), None);
    }

    /// Records `open`, once the upgrade has completed.
    fn opened(&self, engine: &Engine) {
        self.advance(engine, Phase::Upgrading, Phase::Open, StreamEvent::Open);
    }

    /// Records `close`, once, and only for a connection that opened.
    pub fn closed(&self, engine: &Engine, status: Option<(u16, String)>, aborted: bool) {
        self.advance(engine, Phase::Open, Phase::Closed, StreamEvent::Close { status, aborted });
    }

    fn advance(&self, engine: &Engine, from: Phase, to: Phase, event: StreamEvent) {
        let mut phase = self.phase.lock().unwrap();
        if *phase == from {
            *phase = to;
            self.record(engine, &self.request, &self.stub, event);
        }
    }

    /// Records the close of a socket that stub removal ends.
    pub fn going_away(&self, engine: &Engine) {
        self.closed(engine, Some((GOING_AWAY, String::new())), false);
    }
}

/// What a socket plays, one at a time and in the order queued.
enum Queued {
    Command(Command),
    /// The place of a matched message's reply, taken as the message is journaled, so a command sent by a client that
    /// has seen the event plays after the reply. It counts against [`MAX_PENDING_REPLIES`] until taken, also when the
    /// reply has no steps. Dropped unfilled when the reply cannot be made.
    Reply(OwnedSemaphorePermit, oneshot::Receiver<Script>),
}

impl From<Command> for Queued {
    fn from(command: Command) -> Self {
        Self::Command(command)
    }
}

/// Steps to play in turn, with their waits and the stub that sends them.
struct Script {
    steps: Vec<Step>,
    /// The waits before the first step and between steps, besides each step's own.
    initial: Duration,
    between: Duration,
    stub: Arc<Stub>,
}

impl Script {
    /// The steps of `stub`, paced by its `reply.delayMs` and `chunkDelayMs`.
    fn of(stub: &Arc<Stub>, steps: Vec<Step>) -> Self {
        let ms = |key| mock::millis(&stub.reply, key);
        Self { steps, initial: ms("delayMs"), between: ms("chunkDelayMs"), stub: stub.clone() }
    }

    fn play(self) -> impl Stream<Item = (Step, Arc<Stub>)> {
        async_stream::stream! {
            for (i, step) in self.steps.into_iter().enumerate() {
                pause(if i == 0 { self.initial } else { self.between }).await;
                pause(Duration::from_millis(step.delay_ms())).await;
                yield (step, self.stub.clone());
            }
        }
    }
}

/// Waits for `delay`; a zero one does not wait at all, as even `sleep(0)` parks the writer until the next timer tick
/// and replies pile up behind it.
async fn pause(delay: Duration) {
    if !delay.is_zero() {
        sleep(delay).await;
    }
}

/// How a socket ends.
enum End {
    /// The server sends a close frame.
    Close(Option<(u16, String)>),
    /// A client message was over the size limit; the server answers `1009`.
    TooBig,
    /// The client sent one.
    Peer(Option<(u16, String)>),
    /// The connection is dropped, or already broken.
    Abort,
}

/// Registers the socket, journals `open` and returns the `101`. The caller holds the lifecycle read lock.
pub(crate) fn accept(
    s: &Shared,
    upgrade: WebSocketUpgrade,
    id: String,
    stub: &Arc<Stub>,
    (request, exchange): (&Arc<Request>, u64),
    open: Vec<Step>,
) -> Response {
    let connection = Arc::new(Connection {
        id: id.clone(),
        request: request.clone(),
        exchange,
        stub: stub.clone(),
        phase: Default::default(),
    });
    let (queue, mut queued, closed) = s.streams.register(
        id.clone(),
        request.path.clone(),
        request.scope.clone(),
        stub.id.clone(),
        Transport::WebSocket,
        Some(connection.clone()),
    );
    // dropped with the callback if the upgrade never completes, which removes the socket
    let registration = Registration { state: s.clone(), id };
    let open = Script::of(stub, open);
    let stub = stub.clone();
    // the `open` steps, then replies and live commands, one script at a time
    let steps = async_stream::stream! {
        let mut next = Some(open);
        while let Some(script) = next {
            for await step in script.play() {
                yield step;
            }
            next = loop {
                match queued.recv().await {
                    Some(Queued::Command(command)) => break Some(Script {
                        steps: vec![command.step],
                        initial: Duration::ZERO,
                        between: Duration::ZERO,
                        stub: stub.clone(),
                    }),
                    // the permit is dropped with this arm, as the reply no longer waits
                    Some(Queued::Reply(_permit, reply)) => {
                        if let Ok(script) = reply.await {
                            break Some(script);
                        }
                    }
                    None => break None,
                }
            };
        }
    };
    let limit = s.max_body_bytes;
    upgrade.max_message_size(limit).max_frame_size(limit).on_upgrade(move |socket| async move {
        let (state, id) = (&registration.state, &connection.id);
        let open = state.streams.record(id, || connection.opened(&state.engine));
        if !open {
            // stub removal ended it while upgrading; after a reset, neither is recorded
            state.streams.record(id, || connection.going_away(&state.engine));
        }
        serve(socket, steps, queue, closed, &connection, &registration).await;
    })
}

async fn serve(
    socket: WebSocket,
    steps: impl Stream<Item = (Step, Arc<Stub>)>,
    queue: mpsc::UnboundedSender<Queued>,
    closed: oneshot::Receiver<()>,
    connection: &Connection,
    registration: &Registration,
) {
    let state = &registration.state;
    let (mut sink, mut messages) = socket.split();
    // reading goes on while a write waits for the client, or two large messages would deadlock
    // shortcut: a live `abort` waits behind the playing script and a write the client never reads; reset and removal do not
    let exchange = async {
        tokio::select! {
            end = write(&mut sink, steps, state, connection) => end,
            end = read(&mut messages, state, connection, queue) => end,
        }
    };
    // the race also interrupts a delay or a write
    let end = tokio::select! {
        biased;
        _ = closed => going_away(),
        end = exchange => end,
    };
    // recorded before the close frame goes out, so a client that has seen it finds the event
    let status = match &end {
        End::Close(status) | End::Peer(status) => status.clone(),
        End::TooBig => Some(too_big()),
        End::Abort => None,
    };
    let aborted = matches!(end, End::Abort);
    state.streams.remove(&connection.id, |c| c.closed(&state.engine, status, aborted));
    let _ = timeout(CLOSE_TIMEOUT, async {
        match end {
            End::Close(status) => {
                let _ = sink.send(close_of(status)).await;
            }
            End::TooBig => {
                let _ = sink.send(close_of(Some(too_big()))).await;
                // the rest of the message cannot be read; holding the socket lets the close frame arrive before the
                // drop resets the connection
                // shortcut: a client that only writes still gets a reset; drain the raw stream if one needs the code
                pending::<()>().await;
            }
            End::Peer(_) => {}
            End::Abort => return,
        }
        // reads the rest of the closing handshake, so the frame is not lost to a reset connection
        while let Some(Ok(_)) = messages.next().await {}
    })
    .await;
}

/// Answers the client's messages until it ends the connection or breaks a limit.
async fn read(
    messages: &mut SplitStream<WebSocket>,
    state: &Shared,
    connection: &Connection,
    queue: mpsc::UnboundedSender<Queued>,
) -> End {
    let pending = Arc::new(Semaphore::new(MAX_PENDING_REPLIES));
    loop {
        match messages.next().await {
            Some(Ok(message @ (Message::Text(_) | Message::Binary(_)))) => {
                let (place, reply) = oneshot::channel();
                let slot = pending.clone().try_acquire_owned().ok().map(|permit| Queued::Reply(permit, reply));
                let full = slot.is_none();
                let binary = matches!(message, Message::Binary(_));
                let script = match receive(state, connection, message.into_data(), binary, &queue, slot).await {
                    Some(Ok(script)) => script,
                    Some(Err(end)) => return end,
                    None => continue,
                };
                if full {
                    return End::Close(Some((TOO_MANY_PENDING, "too many pending replies".into())));
                }
                let _ = place.send(script);
                // lets the writer take it before the next message is read
                yield_now().await;
            }
            Some(Ok(Message::Close(frame))) => {
                return End::Peer(frame.map(|f| (f.code, f.reason.as_str().to_owned())));
            }
            Some(Ok(_)) => {}
            Some(Err(e)) if is_too_big(&e) => return End::TooBig,
            Some(Err(_)) | None => return End::Abort,
        }
    }
}

/// Matches and journals a message. `Some` is the reply to play, or how the failure to make one ends the socket.
async fn receive(
    state: &Shared,
    connection: &Connection,
    data: Bytes,
    binary: bool,
    queue: &mpsc::UnboundedSender<Queued>,
    slot: Option<Queued>,
) -> Option<Result<Script, End>> {
    let request = message_request(state, connection, data).await;
    // orders matching against reset and stub removal, as for a request
    let _lifecycle = state.lifecycle.read().await;
    // the reply is queued under the lock live commands take, so none sent after the `received` event gets ahead of it
    // the stub lock is taken inside; registration takes them the other way round, but never while `_lifecycle` is held
    let mut served = None;
    state.streams.while_open(&connection.id, || {
        let found = state.engine.serve_message(&request, connection.id.clone(), binary, connection.exchange);
        if let (true, Some(slot)) = (found.is_ok(), slot) {
            // fails only once the writer is gone, which ends the socket
            let _ = queue.send(slot);
        }
        served = Some(found);
    });
    let Some(served) = served else { return Some(Err(going_away())) };
    let Found { stub, tied_with, .. } = match served {
        Ok(found) => found,
        Err(miss) => {
            let hint = log::closest_hint(miss.closest.as_ref());
            log::request(&request, false, &format!("message: no matching stub{hint}"));
            return None;
        }
    };
    let id = stub.id.as_deref().unwrap_or_default();
    match mock::encode(state, &stub, &request) {
        Ok(Plan::Reply { steps }) => {
            let tie = log::tie_warning(id, tied_with.as_deref());
            log::request(&request, true, &format!("message: matched {id}{tie}"));
            webhook::schedule(state, &stub, &request, mock::millis(&stub.reply, "delayMs"));
            Some(Ok(Script::of(&stub, steps)))
        }
        other => {
            let problem = other.err().unwrap_or_else(|| "its kind returned no reply".into());
            log::request(&request, false, &format!("message: {id} failed: {problem}"));
            Some(Err(End::Close(Some((STUB_FAILED, "the message stub failed".into())))))
        }
    }
}

/// Sends the steps until one ends the connection.
async fn write(
    sink: &mut SplitSink<WebSocket, Message>,
    steps: impl Stream<Item = (Step, Arc<Stub>)>,
    state: &Shared,
    connection: &Connection,
) -> End {
    let mut steps = pin!(steps);
    while let Some((step, stub)) = steps.next().await {
        match step {
            Step::Chunk { frame: ByteFrame { data, .. }, binary, .. } => {
                let sent = message_request(state, connection, Bytes::from(data.clone())).await;
                let message = message_of(data, binary);
                // what goes on the wire, which is binary also for a text step that is not UTF-8
                let binary = matches!(message, Message::Binary(_));
                let record = || connection.record(&state.engine, &sent, &stub, StreamEvent::Sent { binary });
                // recorded only once written, so a message that never left is not in the journal
                if sink.send(message).await.is_err() {
                    return End::Abort;
                }
                if !state.streams.record(&connection.id, record) {
                    return going_away();
                }
            }
            Step::Close { status, .. } => return End::Close(status),
            Step::Abort { .. } => return End::Abort,
            // no WebSocket form: registration and live commands reject them
            Step::Raw { .. } | Step::Comment { .. } => {}
        }
    }
    End::Abort
}

fn going_away() -> End {
    End::Close(Some((GOING_AWAY, String::new())))
}

fn too_big() -> (u16, String) {
    (TOO_BIG, "message too big".into())
}

fn close_of(status: Option<(u16, String)>) -> Message {
    Message::Close(status.map(|(code, reason)| CloseFrame { code, reason: reason.into() }))
}

/// The handshake with a message as its body, parsed like a request's.
async fn message_request(state: &Shared, connection: &Connection, data: Bytes) -> Arc<Request> {
    let body = body::read(&state.registry, "", data).await;
    Arc::new(Request { body, stream: Some(connection.id.clone()), ..(*connection.request).clone() })
}

fn message_of(data: Vec<u8>, binary: bool) -> Message {
    if binary {
        return Message::Binary(data.into());
    }
    // a provider's text frame that is not UTF-8 can only travel as binary
    String::from_utf8(data).map_or_else(|e| Message::Binary(e.into_bytes().into()), |t| Message::Text(t.into()))
}

fn is_too_big(error: &axum::Error) -> bool {
    matches!(error.source().and_then(|e| e.downcast_ref()), Some(Error::Capacity(_)))
}

#[cfg(test)]
mod tests {
    use super::*;
    use mokksy_core::journal::EventFilter;
    use mokksy_core::registry::Registry;
    use mokksy_core::request::ScopeFilter;
    use mokksy_core::stub::StubSpec;

    #[test]
    fn a_connection_that_never_opened_records_nothing() {
        // [SRV-160]
        let engine = Engine::default();
        let spec: StubSpec =
            serde_json::from_value(serde_json::json!({"method": "GET", "path": "/x", "reply": {"kind": "raw"}}))
                .unwrap();
        let stub = Arc::new(Stub::compile(spec, None, &Registry::core(), |_, _| Ok(())).unwrap());
        let recorded = |engine: &Engine| {
            engine.events(ScopeFilter::All, &EventFilter::new(None, None, 0, Vec::new()).unwrap()).entries.len()
        };
        let connection = Connection {
            id: "stream-0".into(),
            request: Default::default(),
            exchange: 1,
            stub,
            phase: Default::default(),
        };
        connection.closed(&engine, None, true);
        assert_eq!(recorded(&engine), 0);
        connection.opened(&engine);
        connection.closed(&engine, None, true);
        connection.closed(&engine, None, true);
        assert_eq!(recorded(&engine), 2);
    }
}
