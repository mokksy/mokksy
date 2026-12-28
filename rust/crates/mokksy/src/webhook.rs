//! Delivery of the `then` webhooks of stubs, to allowed hosts only.
use crate::mock::headers_of;
use crate::scope::split_scope;
use crate::Shared;
use mokksy_core::journal::EventKind;
use mokksy_core::request::{RawBody, Request, RequestBody};
use mokksy_core::stub::{Stub, Webhook};
use reqwest::header::{HeaderMap, HeaderName, HeaderValue, ACCEPT, CONTENT_LENGTH, CONTENT_TYPE, TRANSFER_ENCODING};
use reqwest::{redirect, Client, Method, Url};
use std::collections::HashMap;
use std::error::Error;
use std::net::IpAddr;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::Duration;
use tokio::task::AbortHandle;
use tokio::time::sleep;

const MAX_PENDING: usize = 1000;
const TIMEOUT: Duration = Duration::from_secs(10);

/// A webhook that is waiting or being sent.
pub(crate) struct Pending {
    /// Scope of the request that triggered it.
    scope: Option<String>,
    stub: Arc<Stub>,
    task: AbortHandle,
}

/// The client that sends webhooks, where it may send them, and what it has yet to finish.
pub(crate) struct Webhooks {
    client: Client,
    /// Hosts allowed besides loopback; `*` allows all.
    hosts: Vec<String>,
    pending: Mutex<HashMap<u64, Pending>>,
    next_id: AtomicU64,
}

impl Default for Webhooks {
    fn default() -> Self {
        let client = Client::builder().no_proxy().redirect(redirect::Policy::none()).timeout(TIMEOUT).build();
        Self {
            client: client.expect("client without TLS"),
            hosts: Vec::new(),
            pending: Default::default(),
            next_id: Default::default(),
        }
    }
}

impl Webhooks {
    /// Allows the comma-separated `hosts` besides loopback.
    pub fn allow(&mut self, hosts: &str) {
        let hosts = hosts.split(',').map(|h| h.trim().trim_matches(['[', ']']).to_ascii_lowercase());
        self.hosts = hosts.filter(|h| !h.is_empty()).collect();
    }

    /// Fails with a message fit for the client if a webhook cannot be sent.
    pub fn check(&self, webhooks: &[Webhook]) -> Result<(), String> {
        webhooks.iter().try_for_each(|w| self.request(w).map(drop))
    }

    fn request(&self, webhook: &Webhook) -> Result<reqwest::Request, String> {
        // the URL is not echoed: it can hold credentials, and a YAML error is printed
        let url = Url::parse(&webhook.url).map_err(|e| format!("invalid webhook url: {e}"))?;
        if url.scheme() != "http" {
            return Err(format!("webhook url must be http, not {}", url.scheme()));
        }
        let host = url.host_str().unwrap_or_default().trim_matches(['[', ']']);
        let loopback = host == "localhost" || host.parse::<IpAddr>().is_ok_and(|ip| ip.is_loopback());
        if !loopback && !self.hosts.iter().any(|h| h == "*" || h == host) {
            return Err(format!(
                "webhook host '{host}' is not loopback; list the host name, without a port, in {}",
                crate::WEBHOOK_HOSTS_ENV
            ));
        }
        let method = Method::from_bytes(webhook.method.as_bytes())
            .map_err(|_| format!("invalid webhook method {:?}", webhook.method))?;
        let mut headers = HeaderMap::new();
        for (name, value) in &webhook.headers {
            let key =
                HeaderName::from_bytes(name.as_bytes()).map_err(|_| format!("invalid webhook header name {name:?}"))?;
            // they frame the body, which is sent as it is
            if key == CONTENT_LENGTH || key == TRANSFER_ENCODING {
                return Err(format!("webhook header '{key}' is set by the server"));
            }
            let value = HeaderValue::from_str(value).map_err(|_| format!("invalid value of header {name:?}"))?;
            headers.try_append(key, value).map_err(|e| format!("cannot add webhook header {name:?}: {e}"))?;
        }
        headers.try_reserve(4).map_err(|e| format!("too many webhook headers: {e}"))?;
        if !headers.contains_key(CONTENT_TYPE) {
            headers.insert(CONTENT_TYPE, HeaderValue::from_static("application/json"));
        }
        headers.entry(ACCEPT).or_insert(HeaderValue::from_static("*/*"));
        if !webhook.body.is_empty() || matches!(method, Method::POST | Method::PUT | Method::PATCH) {
            headers.insert(CONTENT_LENGTH, HeaderValue::from(webhook.body.len() as u64));
        }
        let request = self.client.request(method, url).headers(headers);
        request.build().map_err(|e| format!("invalid webhook: {}", e.without_url()))
    }

    /// Cancels the webhooks chosen by the triggering request's scope and the sending stub.
    pub fn cancel(&self, chosen: impl Fn(Option<&str>, &Stub) -> bool) {
        self.pending().retain(|_, p| {
            let cancel = chosen(p.scope.as_deref(), &p.stub);
            if cancel {
                p.task.abort();
            }
            !cancel
        });
    }

    fn pending(&self) -> MutexGuard<'_, HashMap<u64, Pending>> {
        self.pending.lock().unwrap()
    }
}

/// Schedules the webhooks of `stub`, matched by `req`, to be sent `after` plus their own delay. The caller holds the
/// lifecycle read lock, so a removal or reset cannot slip between matching and scheduling.
pub(crate) fn schedule(s: &Shared, stub: &Arc<Stub>, req: &Request, after: Duration) {
    for (step, webhook) in stub.then.iter().enumerate() {
        let mut pending = s.webhooks.pending();
        if pending.len() >= MAX_PENDING {
            let reply = Err(format!("not sent: {MAX_PENDING} webhooks are already pending"));
            let (_, event) = outgoing(s, webhook, req.scope.clone());
            s.engine.record_webhook(&event, stub.id.clone(), EventKind::WebhookReply(reply));
            continue;
        }
        let id = s.webhooks.next_id.fetch_add(1, Ordering::Relaxed);
        let delay = after.saturating_add(Duration::from_millis(webhook.delay_ms));
        // the task looks itself up under the mutex held here, so it cannot miss its own entry
        let task = tokio::spawn(deliver(s.clone(), id, delay, stub.clone(), step, req.scope.clone()));
        let entry = Pending { scope: req.scope.clone(), stub: stub.clone(), task: task.abort_handle() };
        pending.insert(id, entry);
    }
}

async fn deliver(s: Shared, id: u64, delay: Duration, stub: Arc<Stub>, step: usize, scope: Option<String>) {
    sleep(delay).await;
    // built only now, so a waiting webhook holds no copy of its body
    let (request, event) = outgoing(&s, &stub.then[step], scope);
    {
        // an abort cannot stop code between awaits, so look again once no removal or reset is running
        let _lifecycle = s.lifecycle.read().await;
        if !s.webhooks.pending().contains_key(&id) {
            return;
        }
        s.engine.record_webhook(&event, stub.id.clone(), EventKind::Webhook);
    }
    let reply = s.webhooks.client.execute(request).await.map(|r| r.status().as_u16()).map_err(describe);
    let _lifecycle = s.lifecycle.read().await;
    if s.webhooks.pending().remove(&id).is_some() {
        s.engine.record_webhook(&event, stub.id.clone(), EventKind::WebhookReply(reply));
    }
}

/// The error with its causes, without the URL.
fn describe(error: reqwest::Error) -> String {
    let error = error.without_url();
    let mut text = error.to_string();
    let mut cause = error.source();
    while let Some(next) = cause {
        text = format!("{text}: {next}");
        cause = next.source();
    }
    text
}

/// The request to send and, for the journal, the same with its path without a scope prefix.
fn outgoing(s: &Shared, webhook: &Webhook, scope: Option<String>) -> (reqwest::Request, Arc<Request>) {
    let mut request = match s.webhooks.request(webhook) {
        Ok(request) => request,
        Err(e) => unreachable!("checked at registration: {e}"),
    };
    *request.body_mut() = Some(webhook.body.clone().into());
    let event = Arc::new(event_of(s, &request, &webhook.body, scope));
    (request, event)
}

/// The outgoing request as the journal shows it, its path without a scope prefix.
fn event_of(s: &Shared, request: &reqwest::Request, body: &[u8], scope: Option<String>) -> Request {
    let url = request.url();
    let mut headers = headers_of(request.headers());
    let host = url.host_str().unwrap_or_default();
    headers.entry("host".into()).or_insert_with(|| url.port().map_or_else(|| host.into(), |p| format!("{host}:{p}")));
    let raw = RawBody::from(body.to_vec());
    // shortcut: a form or multipart body is not parsed by field; parse it if someone matches on its fields
    let parsed = raw.text().and_then(|text| s.registry.decode_body(text));
    Request {
        method: request.method().to_string(),
        path: split_scope(url.path()).1.into(),
        headers,
        query: url.query().map(String::from),
        body: RequestBody::new(raw, parsed),
        scope,
    }
}
