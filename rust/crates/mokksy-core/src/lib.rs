//! Transport-neutral mock engine. Knows nothing about HTTP servers or concrete providers:
//! providers implement [`registry::Encoder`]s and register them; transports feed it [`model::Request`]s.
pub mod builtin;
pub mod matching;
pub mod model;
pub mod plan;
pub mod registry;
pub mod spec;
pub mod store;
