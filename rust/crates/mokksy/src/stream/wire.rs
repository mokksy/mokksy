//! Wire framing and paced delivery. Providers describe frames; only this module sleeps and streams.
use crate::reply::Recorder;
use crate::stream::live::Command;
use axum::{body::Body, body::Bytes, response::Response};
use mokksy_core::plan::{ByteFrame, Framing, Step};
use std::io;
use std::time::Duration;
use tokio::sync::{mpsc::UnboundedReceiver, oneshot};
use tokio::time::sleep;

pub(crate) fn sse_frame(frame: ByteFrame) -> Vec<u8> {
    let ByteFrame { event, id, retry_ms, data } = frame;
    let mut out = Vec::with_capacity(data.len() + 16);
    let fields = [("event", event), ("id", id), ("retry", retry_ms.map(|ms| ms.to_string()))];
    for (name, value) in fields {
        if let Some(value) = value {
            out.extend_from_slice(format!("{name}: {value}\n").as_bytes());
        }
    }
    sse_lines(&mut out, b"data: ", &data);
    out.push(b'\n');
    out
}

/// Writes `data` as lines that each start with `prefix`.
fn sse_lines(out: &mut Vec<u8>, prefix: &[u8], data: &[u8]) {
    // CR, LF and CRLF all end an SSE line; empty and trailing lines are kept. The bytes are never decoded.
    let mut rest = data;
    loop {
        let end = rest.iter().position(|b| matches!(b, b'\n' | b'\r'));
        out.extend_from_slice(prefix);
        out.extend_from_slice(&rest[..end.unwrap_or(rest.len())]);
        out.push(b'\n');
        let Some(end) = end else { break };
        rest = &rest[end + if rest[end..].starts_with(b"\r\n") { 2 } else { 1 }..];
    }
}

fn encode(framing: Framing, frame: ByteFrame) -> Vec<u8> {
    let mut data = match framing {
        Framing::Sse => return sse_frame(frame),
        Framing::Lines | Framing::Raw => frame.data,
    };
    if framing == Framing::Lines {
        data.push(b'\n');
    }
    data
}

/// The bytes a step sends, after recording them; a step that ends the body comes back.
fn take(recorder: &mut Option<Recorder>, framing: Framing, step: Step) -> Result<Bytes, Step> {
    let captures = recorder.as_ref().is_some_and(Recorder::captures);
    let (kept, wire) = match step {
        Step::Chunk { mut frame, error, .. } => {
            if error && framing == Framing::Sse {
                frame.event.get_or_insert_with(|| "error".into());
            }
            (captures.then(|| frame.clone()), encode(framing, frame))
        }
        Step::Raw { data, .. } => (captures.then(|| ByteFrame { data: data.clone(), ..Default::default() }), data),
        // no client receives a comment as data, so it is not journaled
        Step::Comment { data, .. } => {
            let mut wire = Vec::with_capacity(data.len() + 3);
            sse_lines(&mut wire, b": ", &data);
            (None, wire)
        }
        end @ (Step::Abort { .. } | Step::Close { .. }) => return Err(end),
    };
    if let Some(recorder) = recorder {
        recorder.chunk(kept, wire.len());
    }
    Ok(Bytes::from(wire))
}

fn end(recorder: &mut Option<Recorder>, aborted: bool) {
    if let Some(recorder) = recorder {
        recorder.end(aborted);
    }
}

fn response(framing: Framing, content_type: Option<String>, status: Option<u16>, body: Body) -> Response {
    Response::builder()
        .status(status.unwrap_or(200))
        .header("content-type", content_type.as_deref().unwrap_or(framing.content_type()))
        .header("cache-control", "no-cache")
        .body(body)
        .unwrap()
}

/// Plays a script: every step waits its own `delayMs`, after the initial delay and `between` the steps.
pub(crate) fn script(
    framing: Framing,
    content_type: Option<String>,
    status: Option<u16>,
    steps: Vec<Step>,
    initial: Duration,
    between: Duration,
    mut recorder: Option<Recorder>,
) -> Response {
    let stream = async_stream::stream! {
        sleep(initial).await;
        for (i, step) in steps.into_iter().enumerate() {
            if i > 0 { sleep(between).await; }
            sleep(Duration::from_millis(step.delay_ms())).await;
            match take(&mut recorder, framing, step) {
                Ok(bytes) => yield Ok::<_, io::Error>(bytes),
                Err(Step::Abort { .. }) => {
                    end(&mut recorder, true);
                    yield Err(io::Error::new(io::ErrorKind::ConnectionAborted, "aborted by stub"));
                    return;
                }
                Err(_) => break,
            }
        }
        // before the library sees the end, so a client that has read it finds the event
        end(&mut recorder, false);
    };
    response(framing, content_type, status, Body::from_stream(stream))
}

/// Streams commands in order until `Close` or `Abort`. Registry removal cancels immediately and discards the queue.
/// `on_end` runs when the body is dropped, whichever side ended it.
#[allow(clippy::too_many_arguments)] // private, one caller
pub(crate) fn live(
    framing: Framing,
    content_type: Option<String>,
    status: Option<u16>,
    mut commands: UnboundedReceiver<Command>,
    mut closed: oneshot::Receiver<()>,
    initial: Duration,
    on_end: impl Send + 'static,
    mut recorder: Option<Recorder>,
) -> Response {
    let stream = async_stream::stream! {
        let _guard = on_end;
        tokio::select! {
            biased;
            _ = &mut closed => {
                end(&mut recorder, false);
                return;
            }
            _ = sleep(initial) => {}
        }
        loop {
            let command = tokio::select! {
                biased;
                _ = &mut closed => break,
                command = commands.recv() => command.map(|c| c.step),
            };
            let Some(step) = command else { break };
            match take(&mut recorder, framing, step) {
                Ok(bytes) => yield Ok::<_, io::Error>(bytes),
                Err(Step::Abort { .. }) => {
                    end(&mut recorder, true);
                    yield Err(io::Error::new(io::ErrorKind::ConnectionAborted, "aborted by admin"));
                    return;
                }
                Err(_) => break,
            }
        }
        end(&mut recorder, false);
    };
    response(framing, content_type, status, Body::from_stream(stream))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::registration::Transport;
    use crate::stream::live::Streams;
    use futures_util::StreamExt;
    use mokksy_core::request::ScopeFilter;

    #[tokio::test]
    async fn dropping_live_stream_registration_discards_queued_chunks_during_initial_delay() {
        // [SRV-115]
        let streams = Streams::new(1024);
        let (_, commands, closed) = streams.register("live".into(), "/live".into(), None, None, Transport::Http, None);
        let mut body = live(Framing::Raw, None, None, commands, closed, Duration::from_secs(60), (), None)
            .into_body()
            .into_data_stream();

        let frame = ByteFrame { data: b"queued".to_vec(), ..Default::default() };
        let queued = Step::Chunk { delay_ms: 0, frame, binary: false, error: false };
        assert!(streams.send("live", queued).is_ok());
        assert!(futures_util::poll!(body.next()).is_pending());
        streams.close(ScopeFilter::All);
        assert!(matches!(futures_util::poll!(body.next()), std::task::Poll::Ready(None)));
    }

    #[test]
    fn sse_frame_keeps_empty_and_multiline_data() {
        // [SRV-74, SRV-148]
        let data = |d: &[u8]| sse_frame(ByteFrame { data: d.to_vec(), ..Default::default() });
        assert_eq!(data(b""), b"data: \n\n");
        assert_eq!(data(b"a\n"), b"data: a\ndata: \n\n");
        assert_eq!(data(b"a\r\nb\rc"), b"data: a\ndata: b\ndata: c\n\n");
        assert_eq!(data(b"\r\r\n\xff"), b"data: \ndata: \ndata: \xff\n\n");
    }
}
