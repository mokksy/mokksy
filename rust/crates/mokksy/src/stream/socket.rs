//! WebSockets held by `websocket` stubs: one task per socket, which plays the `open` steps, takes live commands and
//! journals what happens.
use crate::stream::live::Registration;
use crate::{body, Shared};
use axum::body::Bytes;
use axum::extract::ws::{CloseFrame, Message, WebSocket, WebSocketUpgrade};
use axum::response::Response;
use futures_util::stream::{SplitSink, SplitStream};
use futures_util::{SinkExt, Stream, StreamExt};
use mokksy_core::engine::Engine;
use mokksy_core::journal::{EventKind, SocketEvent};
use mokksy_core::plan::Step;
use mokksy_core::request::Request;
use mokksy_core::stub::Stub;
use std::error::Error as _;
use std::future::pending;
use std::pin::pin;
use std::sync::Arc;
use std::time::Duration;
use tokio::sync::oneshot;
use tokio::time::{sleep, timeout};
use tungstenite::Error;

/// The code of a socket the server ends on reset or stub removal.
const GOING_AWAY: u16 = 1001;
const TOO_BIG: u16 = 1009;
/// How long a close frame may take to go out and be answered.
const CLOSE_TIMEOUT: Duration = Duration::from_secs(1);

/// What the journal needs to know of one socket.
pub(crate) struct Connection {
    id: String,
    /// The handshake, which every event carries.
    request: Arc<Request>,
    stub: Arc<Stub>,
}

impl Connection {
    fn record(&self, engine: &Engine, request: &Arc<Request>, event: SocketEvent) {
        engine.record_event(request, &self.stub, EventKind::Socket { stream: self.id.clone(), event });
    }

    pub fn closed(&self, engine: &Engine, status: Option<(u16, String)>) {
        self.record(engine, &self.request, SocketEvent::Close(status));
    }

    /// Records the close of a socket that stub removal ends.
    pub fn going_away(&self, engine: &Engine) {
        self.closed(engine, Some((GOING_AWAY, String::new())));
    }
}

/// The waits of the `open` steps.
pub(crate) struct Pacing {
    pub initial: Duration,
    pub between: Duration,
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
    request: &Arc<Request>,
    open: Vec<Step>,
    pacing: Pacing,
) -> Response {
    let connection = Arc::new(Connection { id: id.clone(), request: request.clone(), stub: stub.clone() });
    let (mut commands, closed) = s.streams.register(
        id.clone(),
        request.path.clone(),
        request.scope.clone(),
        stub.id.clone(),
        Some(connection.clone()),
    );
    connection.record(&s.engine, request, SocketEvent::Open);
    // dropped with the callback if the upgrade never completes, which removes the socket
    let registration = Registration { state: s.clone(), id };
    let steps = async_stream::stream! {
        sleep(pacing.initial).await;
        for (i, step) in open.into_iter().enumerate() {
            if i > 0 { sleep(pacing.between).await; }
            let (Step::Chunk { delay_ms, .. } | Step::Abort { delay_ms } | Step::Close { delay_ms, .. }) = &step;
            sleep(Duration::from_millis(*delay_ms)).await;
            yield step;
        }
        while let Some(step) = commands.recv().await {
            yield step;
        }
    };
    let limit = s.max_body_bytes;
    upgrade.max_message_size(limit).max_frame_size(limit).on_upgrade(move |socket| async move {
        serve(socket, steps, closed, &connection, &registration).await;
    })
}

async fn serve(
    socket: WebSocket,
    steps: impl Stream<Item = Step>,
    closed: oneshot::Receiver<()>,
    connection: &Connection,
    registration: &Registration,
) {
    let state = &registration.state;
    let (mut sink, mut messages) = socket.split();
    // reading goes on while a write waits for the client, or two large messages would deadlock
    // shortcut: a live `abort` waits behind a write the client never reads; reset and removal do not
    let exchange = async {
        tokio::select! {
            end = read(&mut messages) => end,
            end = write(&mut sink, steps, state, connection) => end,
        }
    };
    // the race also interrupts a delay or a write
    let end = tokio::select! {
        biased;
        _ = closed => End::Close(Some((GOING_AWAY, String::new()))),
        end = exchange => end,
    };
    // recorded before the close frame goes out, so a client that has seen it finds the event
    let status = match &end {
        End::Close(status) | End::Peer(status) => status.clone(),
        End::TooBig => Some(too_big()),
        End::Abort => None,
    };
    state.streams.remove(&connection.id, |c| c.closed(&state.engine, status));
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

/// Reads the client's messages until it ends the connection or breaks a limit.
async fn read(messages: &mut SplitStream<WebSocket>) -> End {
    loop {
        match messages.next().await {
            // shortcut: client messages are only size-limited; match and record them with message stubs
            Some(Ok(Message::Close(frame))) => {
                return End::Peer(frame.map(|f| (f.code, f.reason.as_str().to_owned())));
            }
            Some(Ok(_)) => {}
            Some(Err(e)) if is_too_big(&e) => return End::TooBig,
            Some(Err(_)) | None => return End::Abort,
        }
    }
}

/// Sends the steps until one ends the connection.
async fn write(
    sink: &mut SplitSink<WebSocket, Message>,
    steps: impl Stream<Item = Step>,
    state: &Shared,
    connection: &Connection,
) -> End {
    let mut steps = pin!(steps);
    while let Some(step) = steps.next().await {
        match step {
            Step::Chunk { frame: (_, data), binary, .. } => {
                let sent = sent_request(state, &connection.request, data.clone()).await;
                let record = || connection.record(&state.engine, &sent, SocketEvent::Sent);
                if !state.streams.while_open(&connection.id, record) {
                    return End::Close(Some((GOING_AWAY, String::new())));
                }
                if sink.send(message_of(data, binary)).await.is_err() {
                    return End::Abort;
                }
            }
            Step::Close { status, .. } => return End::Close(status),
            Step::Abort { .. } => return End::Abort,
        }
    }
    End::Abort
}

fn too_big() -> (u16, String) {
    (TOO_BIG, "message too big".into())
}

fn close_of(status: Option<(u16, String)>) -> Message {
    Message::Close(status.map(|(code, reason)| CloseFrame { code, reason: reason.into() }))
}

/// The handshake with `data` as its body, parsed like a request's.
async fn sent_request(state: &Shared, handshake: &Request, data: Vec<u8>) -> Arc<Request> {
    let body = body::read(&state.registry, "", Bytes::from(data)).await;
    Arc::new(Request { body, ..handshake.clone() })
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
