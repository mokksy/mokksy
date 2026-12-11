//! Control API under `/__mokksy/*`: stub management and request journal.
//! Request and response bodies are the types generated from `mokksy-client/openapi.yaml`, so the wire contract is the spec.
use crate::stream::wire::Command;
use crate::{Shared, State as State_};
use axum::extract::rejection::JsonRejection;
use axum::{
    extract::{
        ws::{Message, WebSocket, WebSocketUpgrade},
        Path, Query, State,
    },
    http::{HeaderName, HeaderValue, StatusCode},
    response::{IntoResponse, Response},
    routing::{delete, get, post},
    Json, Router,
};
use mokksy_client::types::{
    Error, JournalEntry, StreamCommand, StreamCommandAction, StreamInfo, Stub, StubCreated, StubInfo,
};
use mokksy_core::model::Matcher;
use mokksy_core::plan::Plan;
use serde::Deserialize;
use serde_json::Value;

/// Optional query parameters that narrow an admin call; each endpoint reads the ones the spec lists for it.
#[derive(Default, Deserialize)]
struct Filter {
    scope: Option<String>,
    stub: Option<String>,
    path: Option<String>,
}

pub(crate) fn routes() -> Router<Shared> {
    Router::new()
        .route("/__mokksy/health", get(|| async { "ok" }))
        .route("/__mokksy/stubs", get(stubs).post(add_stub).delete(clear_stubs))
        .route("/__mokksy/stubs/{id}", delete(remove_stub))
        .route("/__mokksy/requests", get(requests).delete(clear_requests))
        .route("/__mokksy/unmatched", get(unmatched))
        .route("/__mokksy/reset", post(reset))
        .route("/__mokksy/streams", get(streams))
        .route("/__mokksy/streams/{id}/commands", post(stream_command))
        .route("/__mokksy/streams/{id}/ws", get(stream_ws))
}

/// 201 `StubCreated`, or 400/413 `Error`; axum serializes only the populated side.
async fn add_stub(
    State(s): State<Shared>,
    Query(filter): Query<Filter>,
    payload: Result<Json<Stub>, JsonRejection>,
) -> Response {
    let stub = match payload {
        Ok(Json(stub)) => stub,
        // axum's own reply is 422 plain text; the spec promises an `Error` body, 400 unless the body is too big
        Err(e) => {
            let status = match e.status() {
                StatusCode::PAYLOAD_TOO_LARGE => StatusCode::PAYLOAD_TOO_LARGE,
                _ => StatusCode::BAD_REQUEST,
            };
            return (status, Json(Error { error: e.body_text() })).into_response();
        }
    };
    match register(&s, stub, filter.scope) {
        Ok(id) => (StatusCode::CREATED, Json(StubCreated { id })).into_response(),
        Err(e) => error(e),
    }
}

/// Validates and stores a stub; shared by the admin API and the config file.
pub(crate) fn register(s: &State_, stub: Stub, scope: Option<String>) -> Result<String, String> {
    let kind = stub.respond.kind.clone();
    let encoder = s.registry.get(&kind).ok_or_else(|| format!("unknown respond.kind '{kind}'"))?;
    let mut stub = serde_json::to_value(&stub)
        .and_then(serde_json::from_value::<mokksy_core::model::Stub>)
        .map_err(|e| format!("invalid stub: {e}"))?;
    // dry run catches missing required fields now instead of as a 500 at request time
    s.registry
        .check_fields(&kind, &stub.respond)
        .and_then(|()| encoder(&stub.respond, &Value::Null, 0))
        .and_then(check_plan)
        .and_then(|()| check_headers(&stub.respond))
        .map_err(|e| format!("invalid respond for '{kind}': {e}"))?;
    stub.matchers.iter().try_for_each(check_matcher)?;
    stub.compile()?;
    stub.scope = scope;
    s.stubs.add_with_history(stub, Some(&s.journal))
}

fn check_headers(respond: &Value) -> Result<(), String> {
    let Some(headers) = respond.get("headers").and_then(Value::as_object) else { return Ok(()) };
    for (name, value) in headers {
        HeaderName::from_bytes(name.as_bytes()).map_err(|_| format!("invalid header name {name:?}"))?;
        let value = value.as_str().ok_or_else(|| format!("header {name:?} must be a string"))?;
        HeaderValue::from_str(value).map_err(|_| format!("invalid value of header {name:?}"))?;
    }
    Ok(())
}

async fn stubs(State(s): State<Shared>, Query(filter): Query<Filter>) -> Json<Vec<StubInfo>> {
    let counts = s.journal.match_counts();
    let info = |stub: std::sync::Arc<mokksy_core::model::Stub>| {
        let id = stub.id.clone().unwrap_or_default();
        let match_count = counts.get(&id).copied().unwrap_or(0);
        StubInfo {
            match_count: match_count.try_into().expect("count fits"),
            id,
            name: stub.name.clone(),
            method: stub.method.clone(),
            path: stub.path.clone(),
        }
    };
    let in_scope =
        |stub: &std::sync::Arc<mokksy_core::model::Stub>| filter.scope.is_none() || stub.scope == filter.scope;
    Json(s.stubs.all().into_iter().filter(in_scope).map(info).collect())
}

async fn clear_requests(State(s): State<Shared>, Query(filter): Query<Filter>) -> StatusCode {
    s.journal.clear(filter.scope.as_deref());
    StatusCode::NO_CONTENT
}

/// Rejects what could only fail once a request arrives: a status or header HTTP cannot carry.
fn check_plan(plan: Plan) -> Result<(), String> {
    if let Plan::Body { status, content_type, .. } = plan {
        StatusCode::from_u16(status).map_err(|_| format!("invalid status {status}"))?;
        HeaderValue::from_str(&content_type).map_err(|_| format!("invalid contentType {content_type:?}"))?;
    }
    Ok(())
}

/// A matcher without a condition, or with a relative path, would silently match far more than intended.
fn check_matcher(m: &Matcher) -> Result<(), String> {
    if !m.path.is_empty() && !m.path.starts_with('/') {
        return Err(format!("matcher path '{}' must be empty or start with '/'", m.path));
    }
    if m.equals.is_none() && m.contains.is_none() && m.near.is_none() {
        return Err(format!("matcher '{}' needs `equals` (not null), `contains` or `near`", m.path));
    }
    Ok(())
}

fn error(msg: String) -> Response {
    (StatusCode::BAD_REQUEST, Json(Error { error: msg })).into_response()
}

async fn remove_stub(State(s): State<Shared>, Path(id): Path<String>, Query(filter): Query<Filter>) -> StatusCode {
    if s.stubs.remove_in_scope(&id, filter.scope.as_deref()) {
        StatusCode::NO_CONTENT
    } else {
        StatusCode::NOT_FOUND
    }
}

async fn clear_stubs(State(s): State<Shared>, Query(filter): Query<Filter>) -> StatusCode {
    s.stubs.clear(filter.scope.as_deref());
    StatusCode::NO_CONTENT
}

async fn reset(State(s): State<Shared>, Query(filter): Query<Filter>) -> StatusCode {
    s.stubs.clear(filter.scope.as_deref());
    s.journal.clear(filter.scope.as_deref());
    StatusCode::NO_CONTENT
}

/// The count is repeated in a header, so a client without a JSON parser can read it.
async fn requests(State(s): State<Shared>, Query(filter): Query<Filter>) -> Response {
    let mut entries = s.journal.all(filter.scope.as_deref());
    if filter.stub.is_some() {
        entries.retain(|e| e.matched_stub == filter.stub);
    }
    let count = [("x-mokksy-count", entries.len().to_string())];
    (count, Json(entries.into_iter().map(to_wire).collect::<Vec<_>>())).into_response()
}

async fn unmatched(State(s): State<Shared>, Query(filter): Query<Filter>) -> Json<Vec<JournalEntry>> {
    let entries = s.journal.all(filter.scope.as_deref());
    Json(entries.into_iter().filter(|e| e.matched_stub.is_none()).map(to_wire).collect())
}

fn to_wire(entry: mokksy_core::model::JournalEntry) -> JournalEntry {
    serde_json::to_value(entry).and_then(serde_json::from_value).expect("journal entry matches the spec")
}

async fn streams(State(s): State<Shared>, Query(filter): Query<Filter>) -> Json<Vec<StreamInfo>> {
    let open = s.streams.list(filter.scope.as_deref(), filter.path.as_deref());
    Json(open.into_iter().map(|(id, path, stub_id)| StreamInfo { id, path, stub_id }).collect())
}

fn command_of(c: StreamCommand) -> Command {
    let data = c.data.map(|v| v.as_str().map_or_else(|| v.to_string(), String::from)).unwrap_or_default();
    match c.action {
        StreamCommandAction::Chunk => Command::Chunk((c.event, data)),
        StreamCommandAction::Error => Command::Chunk((c.event.or_else(|| Some("error".into())), data)),
        StreamCommandAction::Close => Command::Close,
        StreamCommandAction::Abort => Command::Abort,
    }
}

async fn stream_command(
    State(s): State<Shared>,
    Path(id): Path<String>,
    payload: Result<Json<StreamCommand>, JsonRejection>,
) -> Response {
    match payload {
        Ok(Json(c)) => match s.streams.send(&id, command_of(c)) {
            true => StatusCode::NO_CONTENT.into_response(),
            false => StatusCode::NOT_FOUND.into_response(),
        },
        Err(e) => error(e.body_text()),
    }
}

/// Same commands as the HTTP endpoint, one JSON object per text message; lets a test drive a stream interactively.
async fn stream_ws(State(s): State<Shared>, Path(id): Path<String>, ws: WebSocketUpgrade) -> Response {
    ws.on_upgrade(move |socket| relay(s, id, socket))
}

async fn relay(s: Shared, id: String, mut socket: WebSocket) {
    while let Some(Ok(message)) = socket.recv().await {
        let Message::Text(text) = message else { continue };
        let delivered = serde_json::from_str::<StreamCommand>(&text).is_ok_and(|c| s.streams.send(&id, command_of(c)));
        if !delivered && socket.send(Message::Text(r#"{"error":"command rejected"}"#.into())).await.is_err() {
            break;
        }
    }
}
