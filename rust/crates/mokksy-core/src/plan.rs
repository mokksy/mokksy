//! What an encoder returns: a body, frames or a stream script. The engine turns it into I/O.

use serde_json::Value;

/// A text frame, `(SSE event name, data)`, as providers build them.
pub type Frame = (Option<String>, String);

/// A frame whose data is bytes, so stream steps and live commands can send any payload unchanged.
#[derive(Clone, Debug, Default)]
pub struct ByteFrame {
    /// The SSE event name.
    pub event: Option<String>,
    /// The SSE `id` field; other framings have none.
    pub id: Option<String>,
    /// The SSE `retry` field, in milliseconds; other framings have none.
    pub retry_ms: Option<u64>,
    pub data: Vec<u8>,
}

/// How chunks are put on the wire.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Framing {
    /// `text/event-stream`: `event:`/`data:` frames.
    Sse,
    /// `application/x-ndjson`: the data followed by a newline.
    Lines,
    /// `application/octet-stream`: the data as is.
    Raw,
}

impl Framing {
    pub fn content_type(self) -> &'static str {
        match self {
            Framing::Sse => "text/event-stream",
            Framing::Lines => "application/x-ndjson",
            Framing::Raw => "application/octet-stream",
        }
    }

    pub fn parse(name: &str) -> Option<Self> {
        match name {
            "ndjson" | "lines" => Some(Framing::Lines),
            "raw" => Some(Framing::Raw),
            _ => None,
        }
    }
}

/// One scripted action of a stream, performed after its own delay.
pub enum Step {
    /// Send a frame; `error` marks it as one, which an SSE stream names `event: error` unless the frame has a name.
    /// `binary` says it was given as bytes (`dataBase64`): a WebSocket sends a binary frame, HTTP ignores it.
    Chunk { delay_ms: u64, frame: ByteFrame, binary: bool, error: bool },
    /// Send `data` without framing, so a stream can break its own protocol. HTTP only.
    Raw { delay_ms: u64, data: Vec<u8> },
    /// Send SSE comment lines.
    Comment { delay_ms: u64, data: Vec<u8> },
    /// Drop the connection mid-body, so the client sees a transport failure instead of a clean end.
    Abort { delay_ms: u64 },
    /// End cleanly; `status` is the code and reason of a WebSocket close frame, which HTTP has no form for.
    Close { delay_ms: u64, status: Option<(u16, String)> },
}

impl Step {
    /// The step's own wait.
    pub fn delay_ms(&self) -> u64 {
        match self {
            Step::Chunk { delay_ms, .. }
            | Step::Raw { delay_ms, .. }
            | Step::Comment { delay_ms, .. }
            | Step::Abort { delay_ms }
            | Step::Close { delay_ms, .. } => *delay_ms,
        }
    }
}

/// What to send back, independent of delays.
pub enum Plan {
    /// A whole reply; providers give text as `String::into_bytes`, `raw` with `bodyBase64` gives any bytes.
    Body { status: u16, content_type: String, body: Vec<u8> },
    /// A script of chunks, errors and aborts, each with its own delay; `status` defaults to 200.
    /// See [`Plan::sse`] and [`Plan::lines`] for the common cases.
    /// `content_type` overrides the framing's, e.g. to send broken SSE as `raw` with `text/event-stream`.
    Script { framing: Framing, content_type: Option<String>, steps: Vec<Step>, status: Option<u16> },
    /// Hold the connection open; chunks arrive later through the admin API (`/__mokksy/streams`).
    /// `status` defaults to 200; `content_type` overrides the framing's.
    Live { framing: Framing, content_type: Option<String>, status: Option<u16> },
    /// Upgrade to a WebSocket, play `open`, then hold it for live commands.
    Socket { open: Vec<Step> },
    /// Answer a message received on a WebSocket by playing `steps` there. A stub whose kind returns this from the
    /// registration dry run (on an empty request) matches messages, never HTTP requests; the request such a stub's
    /// encoder later gets is the handshake with the message as its body.
    ///
    /// Each message is matched alone. An encoder that needs state across the messages of a connection keys it by
    /// [`Request::stream`](crate::request::Request::stream). Those ids are unique only within one server, and nothing
    /// tells the encoder that a connection closed, so bound that state. Body decoders see only UTF-8 messages.
    Reply { steps: Vec<Step> },
}

impl Plan {
    /// A JSON reply with the given `status`.
    pub fn json(status: u16, body: &Value) -> Self {
        Plan::Body { status, content_type: "application/json".into(), body: body.to_string().into_bytes() }
    }

    /// Server-sent events: `(event name, data)` frames.
    pub fn sse(frames: Vec<Frame>) -> Self {
        Self::chunks(Framing::Sse, frames)
    }

    /// Newline-delimited JSON (`application/x-ndjson`), one line per element.
    pub fn lines(lines: Vec<String>) -> Self {
        Self::chunks(Framing::Lines, lines.into_iter().map(|l| (None, l)).collect())
    }

    fn chunks(framing: Framing, frames: Vec<Frame>) -> Self {
        let steps = frames.into_iter().map(|(event, data)| Step::Chunk {
            delay_ms: 0,
            frame: ByteFrame { event, data: data.into_bytes(), ..Default::default() },
            binary: false,
            error: false,
        });
        Plan::Script { framing, content_type: None, steps: steps.collect(), status: None }
    }
}
