//! axum adapter over `mokksy-core`: control API, mock handler and wire framing.
mod admin;
mod body;
pub mod cli;
mod config;
mod log;
mod mock;
mod registration;
mod scope;
mod stream;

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
    router(new_state(registry, max_body_bytes))
}

/// Like [`app_with_limit`], with the stubs of a YAML config file already registered.
pub fn app_with_config(registry: Registry, max_body_bytes: usize, yaml: &str) -> Result<Router, String> {
    let state = new_state(registry, max_body_bytes);
    config::load(&state, yaml)?;
    Ok(router(state))
}

fn new_state(registry: Registry, max_body_bytes: usize) -> Shared {
    Arc::new(State {
        registry,
        engine: Engine::default(),
        streams: live::Streams::default(),
        lifecycle: tokio::sync::RwLock::default(),
        response_ids: AtomicU64::new(0),
        max_body_bytes,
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
