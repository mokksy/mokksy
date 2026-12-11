//! Transport-neutral mock engine. Knows nothing about HTTP servers or concrete providers:
//! providers implement [`registry::Encoder`]s and register them; transports compile [`stub::Stub`]s
//! and feed an [`engine::Engine`] with [`request::Request`]s.
pub mod builtin;
pub mod engine;
pub mod journal;
pub mod matching;
pub mod plan;
pub mod registry;
pub mod request;
pub mod spec;
mod store;
pub mod stub;
#[cfg(feature = "test-util")]
pub mod testing;
