//! Control API under `/__mokksy/*`: stub management and request journal.
//! Request and response bodies are the types generated from `mokksy-client/openapi.yaml`, so the wire contract is the spec.
use crate::stream::live::{Listed, Refused};
use crate::{registration, Shared};
use axum::extract::rejection::JsonRejection;
use axum::{
    extract::{
        ws::{Message, WebSocket, WebSocketUpgrade},
        FromRequestParts, Path, Query, State,
    },
    http::{header::CONTENT_TYPE, StatusCode},
    response::{IntoResponse, Response},
    routing::{get, post},
    Json, Router,
};
use mokksy_client::types::{Error, EventQuery, FieldInfo, KindInfo, StreamInfo, Stub, StubCreated, StubInfo};
use mokksy_core::builtin::command_of;
use mokksy_core::journal::{EventFilter, Events};
use mokksy_core::registry::{Field, COMMON_FIELDS};
use mokksy_core::request::ScopeFilter;
use serde::Deserialize;
use std::collections::HashMap;
use std::sync::Arc;

/// Optional query parameters that narrow an admin call; each endpoint reads the ones the spec lists for it.
#[derive(Default, Deserialize)]
#[serde(deny_unknown_fields)]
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
        .route(
            "/__mokksy/openapi.yaml",
            get(|| async { ([(CONTENT_TYPE, "application/yaml")], mokksy_client::OPENAPI) }),
        )
        .route("/__mokksy/stubs", get(stubs).post(add_stub).delete(clear_stubs))
        .route("/__mokksy/stubs/{id}", get(stub).delete(remove_stub))
        .route("/__mokksy/requests", get(requests).delete(clear_requests))
        .route("/__mokksy/unmatched", get(unmatched))
        .route("/__mokksy/unmatched/messages", get(unmatched_messages))
        .route("/__mokksy/events/query", post(query_events))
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
        Err(e) => return rejected(e),
    };
    let _lifecycle = s.lifecycle.write().await;
    match registration::register(&s, stub, filter.scope) {
        Ok(id) => (StatusCode::CREATED, Json(StubCreated { id })).into_response(),
        Err(e) => error(e),
    }
}

/// axum's own reply is 422 plain text; the spec promises an `Error` body, 400 unless the body is too big.
fn rejected(e: JsonRejection) -> Response {
    let status = match e.status() {
        StatusCode::PAYLOAD_TOO_LARGE => StatusCode::PAYLOAD_TOO_LARGE,
        _ => StatusCode::BAD_REQUEST,
    };
    (status, Json(Error { error: e.body_text() })).into_response()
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
    if let Some(removed) = s.engine.take_stub(&id, filter.scope()) {
        for socket in s.streams.close_stub(&id) {
            socket.going_away(&s.engine);
        }
        s.webhooks.cancel(&s.engine, |_, stub| std::ptr::eq(stub, removed.as_ref()));
        StatusCode::NO_CONTENT
    } else {
        StatusCode::NOT_FOUND
    }
}

async fn clear_stubs(State(s): State<Shared>, filter: Filter) -> StatusCode {
    let _lifecycle = s.lifecycle.write().await;
    let scope = filter.scope();
    s.engine.clear_stubs(scope);
    for socket in s.streams.close(scope) {
        socket.going_away(&s.engine);
    }
    s.webhooks.cancel(&s.engine, |_, stub| scope.admits(stub.scope.as_deref()));
    StatusCode::NO_CONTENT
}

async fn reset(State(s): State<Shared>, filter: Filter) -> StatusCode {
    let _lifecycle = s.lifecycle.write().await;
    let scope = filter.scope();
    // a shared stub's webhook belongs to the scope of the request that triggered it; cancelled before the journal is
    // cleared, so no reply is left in a cleared scope
    s.webhooks.cancel(&s.engine, |request, stub| scope.admits(request) || scope.admits(stub.scope.as_deref()));
    // before the journal is cleared, so a connection that ends by itself leaves no event in a cleared scope
    s.streams.reset(scope);
    s.engine.reset(scope);
    StatusCode::NO_CONTENT
}

/// The count is repeated in a header, so a client without a JSON parser can read it.
async fn requests(State(s): State<Shared>, filter: Filter) -> Response {
    // a stub's matches are counted apart, so the number stays exact after entries are dropped
    let (entries, count) = match &filter.stub {
        Some(id) => s.engine.served_by(id, filter.scope()),
        None => {
            let entries = s.engine.requests(filter.scope());
            let count = entries.len() as u64;
            (entries, count)
        }
    };
    let count = [("x-mokksy-count", count.to_string())];
    (count, Json(entries)).into_response()
}

async fn unmatched(State(s): State<Shared>, filter: Filter) -> Response {
    let entries = match &filter.stub {
        Some(id) => s.engine.near_misses(id, filter.scope()),
        None => s.engine.requests(filter.scope()).into_iter().filter(|e| e.matched_stub.is_none()).collect(),
    };
    let mut dropped = s.engine.dropped_unmatched(filter.scope());
    // only a stub's own lookup sees messages
    if filter.stub.is_some() {
        dropped += s.engine.dropped_unmatched_messages(filter.scope());
    }
    unmatched_reply(entries, dropped)
}

async fn unmatched_messages(State(s): State<Shared>, filter: Filter) -> Response {
    let received = EventFilter::new(None, None, 0, Vec::new()).expect("no matchers").of_kind("received");
    let mut entries = s.engine.events(filter.scope(), &received).entries;
    entries.retain(|e| {
        let closest = e.closest_stub.as_ref().map(|c| c.id.as_str());
        e.matched_stub.is_none() && filter.stub.as_deref().is_none_or(|id| closest == Some(id))
    });
    unmatched_reply(entries, s.engine.dropped_unmatched_messages(filter.scope()))
}

fn unmatched_reply(entries: Vec<mokksy_core::journal::Event>, dropped: u64) -> Response {
    let header = (dropped > 0).then(|| [("mokksy-journal-dropped-unmatched", dropped.to_string())]);
    (header, Json(entries)).into_response()
}

async fn query_events(
    State(s): State<Shared>,
    filter: Filter,
    payload: Result<Json<EventQuery>, JsonRejection>,
) -> Response {
    let query = match payload {
        Ok(Json(query)) => query,
        Err(e) => return rejected(e),
    };
    let negative = |field: &str| format!("{field} must not be negative");
    let parsed = u64::try_from(query.after_seq).map_err(|_| negative("afterSeq")).and_then(|after| {
        let limit = query.limit.map(usize::try_from).transpose().map_err(|_| negative("limit"))?;
        let matchers = serde_json::to_value(&query.match_)
            .and_then(serde_json::from_value)
            .map_err(|e| format!("invalid match: {e}"))?;
        let mut filter = EventFilter::new(query.path, query.stub, after, matchers)?;
        let kind = query.type_.map(|t| t.to_string());
        if let Some(kind) = &kind {
            filter = filter.of_kind(kind);
        }
        if let Some(stream) = query.stream {
            filter = filter.on_stream(stream);
        }
        if let Some(exchange) = query.exchange {
            filter = filter.in_exchange(u64::try_from(exchange).map_err(|_| negative("exchange"))?);
        }
        if let Some(status) = query.status {
            if kind.as_deref().is_some_and(|k| k != "response" && k != "webhookReply") {
                return Err("`status` needs type `response` or `webhookReply`".into());
            }
            filter = filter.with_status(u16::try_from(status).map_err(|_| "invalid status".to_owned())?);
        }
        Ok((filter, limit))
    });
    let (events, limit) = match parsed {
        Ok(parsed) => parsed,
        Err(e) => return error(e),
    };
    let Events { mut entries, dropped_through, last_seq } = s.engine.events(filter.scope(), &events);
    let count = entries.len().to_string();
    entries.truncate(limit.unwrap_or(usize::MAX));
    let headers = [("x-mokksy-count", count), ("mokksy-journal-last-seq", last_seq.to_string())];
    let dropped = dropped_through.map(|seq| [("mokksy-journal-dropped-through", seq.to_string())]);
    (headers, dropped, Json(entries)).into_response()
}

async fn kinds(State(s): State<Shared>) -> Json<Vec<KindInfo>> {
    let field = |kind: &str, &(name, field): &(&str, Field)| FieldInfo {
        name: name.into(),
        default: s.registry.default_of(kind, name),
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
    let info = |l: Listed| {
        let kind = l.websocket.then(|| "websocket".to_owned());
        StreamInfo { id: l.id, path: l.path, stub_id: l.stub_id, kind }
    };
    Json(open.into_iter().map(info).collect())
}

async fn stream_command(
    State(s): State<Shared>,
    Path(id): Path<String>,
    payload: Result<Json<serde_json::Value>, JsonRejection>,
) -> Response {
    let command = match payload {
        Ok(Json(c)) => command_of(&c),
        Err(e) => Err(e.body_text()),
    };
    match command.map_err(Refused::Invalid).and_then(|c| s.streams.send(&id, c)) {
        Ok(()) => StatusCode::NO_CONTENT.into_response(),
        Err(Refused::NotOpen) => StatusCode::NOT_FOUND.into_response(),
        Err(Refused::Invalid(e)) => error(e),
        Err(Refused::Full(e)) => (StatusCode::TOO_MANY_REQUESTS, Json(Error { error: e })).into_response(),
    }
}

/// Same commands as the HTTP endpoint, one JSON object per text message; lets a test drive a stream interactively.
async fn stream_ws(State(s): State<Shared>, Path(id): Path<String>, ws: WebSocketUpgrade) -> Response {
    ws.on_upgrade(move |socket| relay(s, id, socket))
}

async fn relay(s: Shared, id: String, mut socket: WebSocket) {
    while let Some(Ok(message)) = socket.recv().await {
        let Message::Text(text) = message else { continue };
        let command = serde_json::from_str(&text).map_err(|e| e.to_string()).and_then(|c| command_of(&c));
        let error = match command.map_err(Refused::Invalid).and_then(|c| s.streams.send(&id, c)) {
            Ok(()) => continue,
            Err(Refused::NotOpen) => "stream is not open".to_owned(),
            Err(Refused::Invalid(reason) | Refused::Full(reason)) => reason,
        };
        let reply = serde_json::json!({ "error": error });
        if socket.send(Message::Text(reply.to_string().into())).await.is_err() {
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
            Ok(Plan::Live { framing: Framing::Sse, content_type: None, status: None })
        });
        let state = crate::new_state(registry, crate::DEFAULT_MAX_BODY_BYTES, Default::default(), "");
        let stub =
            serde_json::from_value(serde_json::json!({"path": "/live", "reply": {"kind": "test.live"}})).unwrap();
        registration::register(&state, stub, None).unwrap();
        let request = axum::http::Request::get("/live").body(axum::body::Body::empty()).unwrap();
        let open = tokio::spawn(crate::mock::handle(State(state.clone()), request));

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
