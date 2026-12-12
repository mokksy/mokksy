//! What an encoder returns: a body, frames or a stream script. The engine turns it into I/O.

use serde_json::Value;

pub type Frame = (Option<String>, String);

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
            "sse" => Some(Framing::Sse),
            "ndjson" | "lines" => Some(Framing::Lines),
            "raw" => Some(Framing::Raw),
            _ => None,
        }
    }
}

/// One scripted action of a stream, performed after its own delay.
pub enum Step {
    /// Send a frame; an error is just a frame the script marks as one (SSE `event: error` by default).
    Chunk { delay_ms: u64, frame: Frame },
    /// Drop the connection mid-body, so the client sees a transport failure instead of a clean end.
    Abort { delay_ms: u64 },
}

/// What to send back, independent of delays.
pub enum Plan {
    Body {
        status: u16,
        content_type: String,
        body: String,
    },
    /// A script of chunks, errors and aborts, each with its own delay; `status` defaults to 200.
    /// See [`Plan::sse`] and [`Plan::lines`] for the common cases.
    Script {
        framing: Framing,
        steps: Vec<Step>,
        status: Option<u16>,
    },
    /// Hold the connection open; chunks arrive later through the admin API (`/__mokksy/streams`).
    /// `status` defaults to 200.
    Live {
        framing: Framing,
        status: Option<u16>,
    },
}

impl Plan {
    /// A JSON reply with the given `status`.
    pub fn json(status: u16, body: &Value) -> Self {
        Plan::Body { status, content_type: "application/json".into(), body: body.to_string() }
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
        let steps = frames.into_iter().map(|frame| Step::Chunk { delay_ms: 0, frame }).collect();
        Plan::Script { framing, steps, status: None }
    }
}
