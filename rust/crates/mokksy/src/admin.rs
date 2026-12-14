//! Control API under `/__mokksy/*`: stub management and request journal.
//! Request and response bodies are the types generated from `mokksy-client/openapi.yaml`, so the wire contract is the spec.
use crate::stream::wire::Command;
use crate::{registration, Shared};
use axum::extract::rejection::JsonRejection;
use axum::{
    extract::{
        ws::{Message, WebSocket, WebSocketUpgrade},
        FromRequestParts, Path, Query, State,
    },
    http::StatusCode,
    response::{IntoResponse, Response},
    routing::{get, post},
    Json, Router,
};
use mokksy_client::types::{
    Error, FieldInfo, JournalEntry, KindInfo, StreamCommand, StreamCommandAction, StreamInfo, Stub, StubCreated,
    StubInfo,
};
use mokksy_core::registry::{Field, COMMON_FIELDS};
use mokksy_core::request::ScopeFilter;
use serde::Deserialize;
use std::collections::HashMap;
use std::sync::Arc;

/// Optional query parameters that narrow an admin call; each endpoint reads the ones the spec lists for it.
#[derive(Default, Deserialize)]
struct Filter {
    scope: Option<String>,
    #[serde(default)]
    unscoped: bool,
    stub: Option<String>,
    path: Option<String>,
}

impl Filter {
    fn scope(&self) -> ScopeFilter<'_> {
        match (self.unscoped, self.scope.as_deref()) {
            (true, _) => ScopeFilter::Default,
            (false, Some(id)) => ScopeFilter::Only(id),
            (false, None) => ScopeFilter::All,
        }
    }
}

/// Rejects an empty `scope`, or `scope` with `unscoped`, with 400 `Error`, once for every endpoint that takes a
/// [Filter].
impl<S: Send + Sync> FromRequestParts<S> for Filter {
    type Rejection = Response;

    async fn from_request_parts(parts: &mut axum::http::request::Parts, state: &S) -> Result<Self, Response> {
        let Query(filter) = Query::<Filter>::from_request_parts(parts, state)
            .await
            .map_err(|e| (StatusCode::BAD_REQUEST, Json(Error { error: e.body_text() })).into_response())?;
        match filter.scope.as_deref() {
            Some("") => Err(error("scope must not be empty".into())),
            Some(_) if filter.unscoped => Err(error("scope and unscoped cannot be combined".into())),
            _ => Ok(filter),
        }
    }
}

pub(crate) fn routes() -> Router<Shared> {
    Router::new()
        .route("/__mokksy/health", get(|| async { "ok" }))
        .route("/__mokksy/stubs", get(stubs).post(add_stub).delete(clear_stubs))
        .route("/__mokksy/stubs/{id}", get(stub).delete(remove_stub))
        .route("/__mokksy/requests", get(requests).delete(clear_requests))
        .route("/__mokksy/unmatched", get(unmatched))
        .route("/__mokksy/reset", post(reset))
        .route("/__mokksy/kinds", get(kinds))
        .route("/__mokksy/streams", get(streams))
        .route("/__mokksy/streams/{id}/commands", post(stream_command))
        .route("/__mokksy/streams/{id}/ws", get(stream_ws))
}

/// 201 `StubCreated`, or 400/413 `Error`; axum serializes only the populated side.
async fn add_stub(State(s): State<Shared>, filter: Filter, payload: Result<Json<Stub>, JsonRejection>) -> Response {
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
    match registration::register(&s, stub, filter.scope) {
        Ok(id) => (StatusCode::CREATED, Json(StubCreated { id })).into_response(),
        Err(e) => error(e),
    }
}

fn stub_info(counts: &HashMap<String, u64>, stub: Arc<mokksy_core::stub::Stub>) -> StubInfo {
    let id = stub.id.clone().unwrap_or_default();
    let match_count = counts.get(&id).copied().unwrap_or(0);
    StubInfo {
        match_count: match_count.try_into().expect("count fits"),
        id,
        name: stub.name.clone(),
        method: stub.method.clone(),
        path: stub.path.clone(),
    }
}

async fn stubs(State(s): State<Shared>, filter: Filter) -> Json<Vec<StubInfo>> {
    // reset/clear take the write lock; reading under the read lock keeps stubs and counts consistent
    let _lifecycle = s.lifecycle.read().await;
    let counts = s.engine.match_counts();
    Json(s.engine.stubs(filter.scope()).into_iter().map(|stub| stub_info(&counts, stub)).collect())
}

/// 200 `StubInfo`, or 404 if no stub with this id is in the selected scopes.
async fn stub(State(s): State<Shared>, Path(id): Path<String>, filter: Filter) -> Response {
    let _lifecycle = s.lifecycle.read().await;
    let counts = s.engine.match_counts();
    match s.engine.stubs(filter.scope()).into_iter().find(|stub| stub.id.as_deref() == Some(&id)) {
        Some(stub) => Json(stub_info(&counts, stub)).into_response(),
        None => StatusCode::NOT_FOUND.into_response(),
    }
}

async fn clear_requests(State(s): State<Shared>, filter: Filter) -> StatusCode {
    s.engine.clear_requests(filter.scope());
    StatusCode::NO_CONTENT
}

fn error(msg: String) -> Response {
    (StatusCode::BAD_REQUEST, Json(Error { error: msg })).into_response()
}

async fn remove_stub(State(s): State<Shared>, Path(id): Path<String>, filter: Filter) -> StatusCode {
    let _lifecycle = s.lifecycle.write().await;
    if s.engine.remove(&id, filter.scope()) {
        s.streams.close_stub(&id);
        StatusCode::NO_CONTENT
    } else {
        StatusCode::NOT_FOUND
    }
}

async fn clear_stubs(State(s): State<Shared>, filter: Filter) -> StatusCode {
    let _lifecycle = s.lifecycle.write().await;
    let scope = filter.scope();
    s.engine.clear_stubs(scope);
    s.streams.close(scope);
    StatusCode::NO_CONTENT
}

async fn reset(State(s): State<Shared>, filter: Filter) -> StatusCode {
    let _lifecycle = s.lifecycle.write().await;
    let scope = filter.scope();
    s.engine.reset(scope);
    s.streams.close(scope);
    StatusCode::NO_CONTENT
}

/// The count is repeated in a header, so a client without a JSON parser can read it.
async fn requests(State(s): State<Shared>, filter: Filter) -> Response {
    let mut entries = s.engine.requests(filter.scope());
    if filter.stub.is_some() {
        entries.retain(|e| e.matched_stub == filter.stub);
    }
    let count = [("x-mokksy-count", entries.len().to_string())];
    (count, Json(entries.into_iter().map(to_wire).collect::<Vec<_>>())).into_response()
}

async fn unmatched(State(s): State<Shared>, filter: Filter) -> Json<Vec<JournalEntry>> {
    let entries = s.engine.requests(filter.scope());
    let closest_to = |e: &mokksy_core::journal::JournalEntry| {
        filter.stub.is_none() || e.closest_stub.as_ref().map(|c| &c.id) == filter.stub.as_ref()
    };
    Json(entries.into_iter().filter(|e| e.matched_stub.is_none() && closest_to(e)).map(to_wire).collect())
}

fn to_wire(entry: mokksy_core::journal::JournalEntry) -> JournalEntry {
    serde_json::to_value(entry).and_then(serde_json::from_value).expect("journal entry matches the spec")
}

/// The value a kind uses for a field the stub leaves out, where that is a fixed value.
fn default_of(kind: &str, name: &str) -> Option<serde_json::Value> {
    use serde_json::json;
    let finish = |dflt: &str| (name == "finishReason").then(|| json!(dflt));
    match (kind, name) {
        (_, "delayMs" | "chunkDelayMs") => Some(json!(0)),
        (_, "headers") => Some(json!({})),
        ("raw" | "sse" | "stream" | "live", "status") => Some(json!(200)),
        ("raw", "contentType") => Some(json!("application/json")),
        ("stream" | "live", "framing") => Some(json!("sse")),
        ("a2a.stream", "bare") => Some(json!(false)),
        ("openai.moderation", "flagged") => Some(json!(false)),
        // the OpenAI and Anthropic finish reasons depend on `toolCalls`, so they have no fixed default
        (k, _) if k.starts_with("gemini.") => finish("STOP"),
        (k, _) if k.starts_with("ollama.") => finish("stop"),
        _ => None,
    }
}

async fn kinds(State(s): State<Shared>) -> Json<Vec<KindInfo>> {
    let field = |kind: &str, &(name, field): &(&str, Field)| FieldInfo {
        name: name.into(),
        default: default_of(kind, name),
        type_: match field {
            Field::Str => "string",
            Field::Int | Field::UInt => "integer",
            Field::Bool => "boolean",
            Field::Array => "array",
            Field::Object => "object",
            Field::Any => "any",
        }
        .into(),
    };
    // `kind` is the discriminator, not a field a builder sets
    let common = COMMON_FIELDS.iter().filter(|f| f.0 != "kind");
    let kinds = s.registry.kinds().map(|(kind, own)| KindInfo {
        kind: kind.into(),
        fields: own.unwrap_or_default().iter().chain(common.clone()).map(|f| field(kind, f)).collect(),
        checked: own.is_some(),
    });
    Json(kinds.collect())
}

async fn streams(State(s): State<Shared>, filter: Filter) -> Json<Vec<StreamInfo>> {
    let open = s.streams.list(filter.scope(), filter.path.as_deref());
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

#[cfg(test)]
mod tests {
    use super::*;
    use mokksy_core::plan::{Framing, Plan};
    use mokksy_core::registry::Registry;
    use std::sync::{Barrier, LazyLock};

    #[tokio::test(flavor = "multi_thread", worker_threads = 2)]
    async fn reset_waits_for_a_matched_live_stream_to_register() {
        // [SRV-115]
        static ENCODING: LazyLock<Barrier> = LazyLock::new(|| Barrier::new(2));
        static RESUME: LazyLock<Barrier> = LazyLock::new(|| Barrier::new(2));

        let mut registry = Registry::core();
        registry.add("test.live", |_, req, _| {
            if req.path == "/live" {
                ENCODING.wait();
                RESUME.wait();
            }
            Ok(Plan::Live { framing: Framing::Sse, status: None })
        });
        let state = crate::new_state(registry, crate::DEFAULT_MAX_BODY_BYTES);
        let stub =
            serde_json::from_value(serde_json::json!({"path": "/live", "respond": {"kind": "test.live"}})).unwrap();
        registration::register(&state, stub, None).unwrap();
        let open = tokio::spawn(crate::mock::handle(
            State(state.clone()),
            axum::http::Method::GET,
            "/live".parse().unwrap(),
            axum::http::HeaderMap::new(),
            axum::body::Body::empty(),
        ));

        ENCODING.wait();
        let mut reset = std::pin::pin!(reset(State(state.clone()), Filter::default()));
        let early = futures_util::poll!(&mut reset);
        RESUME.wait();

        assert!(early.is_pending(), "reset completed before the stream registered");
        assert_eq!(reset.await, StatusCode::NO_CONTENT);
        let response = open.await.unwrap();
        assert!(response.headers().contains_key("x-mokksy-stream-id"));
        assert!(state.streams.list(ScopeFilter::All, None).is_empty());
    }
}
