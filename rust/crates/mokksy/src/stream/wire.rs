//! Wire framing and paced delivery. Providers describe frames; only this module sleeps and streams.
use axum::{body::Body, body::Bytes, response::Response};
use mokksy_core::plan::{Frame, Framing, Step};
use std::io;
use std::time::Duration;
use tokio::sync::mpsc::UnboundedReceiver;
use tokio::time::sleep;

pub(crate) fn sse_frame((event, data): Frame) -> String {
    let mut out = String::new();
    if let Some(e) = event {
        out.push_str(&format!("event: {e}\n"));
    }
    // CR, LF and CRLF all end an SSE line; `split` keeps empty and trailing lines, which `lines` would drop
    for line in data.replace("\r\n", "\n").split(['\n', '\r']) {
        out.push_str(&format!("data: {line}\n"));
    }
    out.push('\n');
    out
}

/// One live-stream command, from the admin API or a WebSocket.
pub(crate) enum Command {
    Chunk(Frame),
    /// Ends the body cleanly.
    Close,
    /// Drops the connection mid-body.
    Abort,
}

fn encode(framing: Framing, frame: Frame) -> String {
    match framing {
        Framing::Sse => sse_frame(frame),
        Framing::Lines => frame.1 + "\n",
        Framing::Raw => frame.1,
    }
}

fn response(framing: Framing, status: Option<u16>, body: Body) -> Response {
    Response::builder()
        .status(status.unwrap_or(200))
        .header("content-type", framing.content_type())
        .header("cache-control", "no-cache")
        .body(body)
        .unwrap()
}

/// Plays a script: every step waits its own `delayMs`, after the initial delay and `between` the steps.
pub(crate) fn script(
    framing: Framing,
    status: Option<u16>,
    steps: Vec<Step>,
    initial: Duration,
    between: Duration,
) -> Response {
    let stream = async_stream::stream! {
        sleep(initial).await;
        for (i, step) in steps.into_iter().enumerate() {
            if i > 0 { sleep(between).await; }
            match step {
                Step::Chunk { delay_ms, frame } => {
                    sleep(Duration::from_millis(delay_ms)).await;
                    yield Ok::<_, io::Error>(Bytes::from(encode(framing, frame)));
                }
                Step::Abort { delay_ms } => {
                    sleep(Duration::from_millis(delay_ms)).await;
                    yield Err(io::Error::new(io::ErrorKind::ConnectionAborted, "aborted by stub"));
                    return;
                }
            }
        }
    };
    response(framing, status, Body::from_stream(stream))
}

/// Streams whatever arrives on `commands` until `Close`, `Abort` or every sender is gone.
/// `on_end` runs when the body is dropped, whichever side ended it.
pub(crate) fn live(
    framing: Framing,
    status: Option<u16>,
    mut commands: UnboundedReceiver<Command>,
    initial: Duration,
    on_end: impl Send + 'static,
) -> Response {
    let stream = async_stream::stream! {
        let _guard = on_end;
        sleep(initial).await;
        while let Some(command) = commands.recv().await {
            match command {
                Command::Chunk(frame) => yield Ok::<_, io::Error>(Bytes::from(encode(framing, frame))),
                Command::Close => return,
                Command::Abort => {
                    yield Err(io::Error::new(io::ErrorKind::ConnectionAborted, "aborted by admin"));
                    return;
                }
            }
        }
    };
    response(framing, status, Body::from_stream(stream))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sse_frame_keeps_empty_and_multiline_data() {
        let data = |d: &str| sse_frame((None, d.into()));
        assert_eq!(data(""), "data: \n\n");
        assert_eq!(data("a\n"), "data: a\ndata: \n\n");
        assert_eq!(data("a\r\nb\rc"), "data: a\ndata: b\ndata: c\n\n");
    }
}
