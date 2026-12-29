//! axum adapter over `mokksy-core`: control API, mock handler and wire framing.
mod admin;
mod body;
pub mod cli;
mod config;
mod log;
mod mock;
mod registration;
mod reply;
mod scope;
mod stream;
mod webhook;

/// Silences the request log on stderr (`--quiet`).
pub fn set_quiet(quiet: bool) {
    log::QUIET.store(quiet, std::sync::atomic::Ordering::Relaxed);
}

use axum::{extract::DefaultBodyLimit, Router};
use mokksy_core::engine::Engine;
use mokksy_core::registry::Registry;
use std::sync::atomic::AtomicU64;
use std::sync::Arc;
use stream::live;

/// Environment variable of the `mokksy` binary that raises the request body limit.
pub const MAX_BODY_ENV: &str = "MOKKSY_MAX_BODY_BYTES";
/// Request body limit when [`MAX_BODY_ENV`] is unset: 2 MiB.
pub const DEFAULT_MAX_BODY_BYTES: usize = 2 * 1024 * 1024;

/// Parses the value of [`MAX_BODY_ENV`]; `None` (unset) means the default.
pub fn parse_max_body_bytes(value: Option<&str>) -> Result<usize, String> {
    match value {
        None => Ok(DEFAULT_MAX_BODY_BYTES),
        Some(v) => v.trim().parse().map_err(|_| format!("{MAX_BODY_ENV} must be a number of bytes, got '{v}'")),
    }
}

pub use mokksy_core::journal::JournalLimits;

/// Environment variable of the `mokksy` binary that limits the journal's entry count.
pub const JOURNAL_ENTRIES_ENV: &str = "MOKKSY_JOURNAL_MAX_ENTRIES";
/// Environment variable of the `mokksy` binary that limits the journal's bytes.
pub const JOURNAL_BYTES_ENV: &str = "MOKKSY_JOURNAL_MAX_BYTES";

/// Environment variable of the `mokksy` binary that lists, comma-separated, the hosts webhooks may reach besides
/// loopback; `*` allows all.
pub const WEBHOOK_HOSTS_ENV: &str = "MOKKSY_WEBHOOK_HOSTS";

/// Environment variable of the `mokksy` binary that records reply bodies and stream chunks: `true` or `false`.
pub const JOURNAL_RESPONSES_ENV: &str = "MOKKSY_JOURNAL_RESPONSES";

/// Parses [`JOURNAL_RESPONSES_ENV`]; `None` (unset) means `false`.
pub(crate) fn parse_journal_responses(value: Option<&str>) -> Result<bool, String> {
    match value.map(str::trim) {
        None | Some("false") => Ok(false),
        Some("true") => Ok(true),
        Some(v) => Err(format!("{JOURNAL_RESPONSES_ENV} must be true or false, got '{v}'")),
    }
}

/// Parses [`JOURNAL_ENTRIES_ENV`] and [`JOURNAL_BYTES_ENV`]. An unset byte limit grows with the body limit, so
/// raising only [`MAX_BODY_ENV`] still starts.
pub fn parse_journal_limits(
    entries: Option<&str>,
    bytes: Option<&str>,
    max_body_bytes: usize,
) -> Result<JournalLimits, String> {
    let number = |name: &str, v: &str| {
        let n: Option<usize> = v.trim().parse().ok().filter(|n| *n > 0);
        n.ok_or_else(|| format!("{name} must be a positive number, got '{v}'"))
    };
    let default = default_journal_limits(max_body_bytes);
    check_journal_limits(
        JournalLimits {
            max_entries: entries.map(|v| number(JOURNAL_ENTRIES_ENV, v)).transpose()?.unwrap_or(default.max_entries),
            max_bytes: bytes.map(|v| number(JOURNAL_BYTES_ENV, v)).transpose()?.unwrap_or(default.max_bytes),
        },
        max_body_bytes,
    )
}

fn check_journal_limits(journal: JournalLimits, max_body_bytes: usize) -> Result<JournalLimits, String> {
    let min = min_journal_bytes(max_body_bytes);
    if journal.max_bytes < min {
        return Err(format!(
            "{JOURNAL_BYTES_ENV} must be at least {min}, 16 times the {max_body_bytes} bytes of {MAX_BODY_ENV}"
        ));
    }
    Ok(journal)
}

/// The smallest byte limit that holds several requests of the largest size, copies included.
fn min_journal_bytes(max_body_bytes: usize) -> usize {
    max_body_bytes.saturating_mul(2 * mokksy_core::journal::BUCKETS)
}

fn default_journal_limits(max_body_bytes: usize) -> JournalLimits {
    let default = JournalLimits::default();
    JournalLimits { max_bytes: default.max_bytes.max(min_journal_bytes(max_body_bytes)), ..default }
}

/// Shared server state; each field has one responsibility.
pub(crate) struct State {
    pub registry: Registry,
    pub engine: Engine,
    pub streams: live::Streams,
    /// Orders matching and live stream registration against stub removal and reset.
    pub lifecycle: tokio::sync::RwLock<()>,
    /// Unique ids handed to encoders (response ids).
    pub response_ids: AtomicU64,
    /// Largest accepted request body, for stubs and mocked requests alike.
    pub max_body_bytes: usize,
    pub webhooks: webhook::Webhooks,
    /// Whether to journal reply bodies and chunks of stubs that do not say.
    pub journal_responses: bool,
}
pub(crate) type Shared = Arc<State>;

/// Core encoders plus every bundled provider. Add a provider crate here: one line.
pub fn default_registry() -> Registry {
    let mut r = Registry::core();
    mokksy_openai::register(&mut r);
    mokksy_anthropic::register(&mut r);
    mokksy_ollama::register(&mut r);
    mokksy_mcp::register(&mut r);
    mokksy_gemini::register(&mut r);
    mokksy_a2a::register(&mut r);
    r
}

/// Server with the bundled providers.
pub fn app() -> Router {
    app_with(default_registry())
}

/// Server with a custom provider set (embedders can `registry.add(..)` their own mocks).
pub fn app_with(registry: Registry) -> Router {
    app_with_limit(registry, DEFAULT_MAX_BODY_BYTES)
}

/// Like [`app_with`], accepting request bodies up to `max_body_bytes`.
pub fn app_with_limit(registry: Registry, max_body_bytes: usize) -> Router {
    router(new_state(registry, max_body_bytes, default_journal_limits(max_body_bytes), ""))
}

/// Like [`app_with_limit`], with a journal kept within `journal`. Fails if its byte limit is under 16 bodies.
pub fn app_with_journal_limits(
    registry: Registry,
    max_body_bytes: usize,
    journal: JournalLimits,
) -> Result<Router, String> {
    build(registry, max_body_bytes, journal, None, Settings::default())
}

/// Like [`app_with_limit`], with the stubs of a YAML config file already registered.
pub fn app_with_config(registry: Registry, max_body_bytes: usize, yaml: &str) -> Result<Router, String> {
    let journal = default_journal_limits(max_body_bytes);
    build(registry, max_body_bytes, journal, Some(yaml), Settings::default())
}

/// What only the `mokksy` binary configures, from its environment.
#[derive(Default)]
pub(crate) struct Settings {
    pub webhook_hosts: String,
    pub journal_responses: bool,
}

fn build(
    registry: Registry,
    max_body_bytes: usize,
    journal: JournalLimits,
    yaml: Option<&str>,
    settings: Settings,
) -> Result<Router, String> {
    let journal = check_journal_limits(journal, max_body_bytes)?;
    let mut state = new_state(registry, max_body_bytes, journal, &settings.webhook_hosts);
    Arc::get_mut(&mut state).expect("not shared yet").journal_responses = settings.journal_responses;
    if let Some(yaml) = yaml {
        config::load(&state, yaml)?;
    }
    Ok(router(state))
}

fn new_state(registry: Registry, max_body_bytes: usize, journal: JournalLimits, webhook_hosts: &str) -> Shared {
    Arc::new(State {
        registry,
        engine: Engine::with_journal_limits(journal),
        streams: live::Streams::new(max_body_bytes.saturating_mul(live::PENDING_BYTES_PER_BODY_LIMIT)),
        lifecycle: tokio::sync::RwLock::default(),
        response_ids: AtomicU64::new(0),
        max_body_bytes,
        webhooks: webhook::Webhooks::new(webhook_hosts),
        journal_responses: false,
    })
}

fn router(state: Shared) -> Router {
    admin::routes().fallback(mock::handle).layer(DefaultBodyLimit::max(state.max_body_bytes)).with_state(state)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn body_limit_is_parsed_or_rejected() {
        assert_eq!(parse_max_body_bytes(None), Ok(DEFAULT_MAX_BODY_BYTES));
        assert_eq!(parse_max_body_bytes(Some("10485760")), Ok(10_485_760));
        assert!(parse_max_body_bytes(Some("10MB")).is_err());
    }

    #[test]
    fn journal_limits_are_parsed_or_rejected() {
        // [SRV-150]
        let limits =
            |entries, bytes, body| parse_journal_limits(entries, bytes, body).map(|l| (l.max_entries, l.max_bytes));
        let mib = 1024 * 1024;
        assert_eq!(limits(None, None, 2 * mib), Ok((200_000, 64 * mib)));
        assert_eq!(limits(None, None, 10 * mib), Ok((200_000, 160 * mib)), "grows with the body limit");
        assert_eq!(limits(Some("5"), Some("160"), 10), Ok((5, 160)));
        for (entries, bytes) in [(Some("0"), None), (Some("x"), None), (None, Some("0")), (None, Some("159"))] {
            assert!(limits(entries, bytes, 10).is_err(), "{entries:?} {bytes:?}");
        }
    }

    #[test]
    fn default_registry_bundles_every_provider() {
        let r = default_registry();
        for kind in [
            "raw",
            "openai.chat",
            "anthropic.messages",
            "ollama.chat",
            "mcp.result",
            "gemini.generate",
            "gemini.embed",
            "a2a.result",
        ] {
            assert!(r.get(kind).is_some(), "{kind} is not registered");
        }
    }
}
