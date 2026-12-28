//! Types (`types::*`) and a `Client` generated at build time from [`OPENAPI`].
#![allow(clippy::all, missing_docs, unused_imports, dead_code)]
include!(concat!(env!("OUT_DIR"), "/admin.rs"));

/// The admin API's OpenAPI document, which the server serves and the types here come from.
pub const OPENAPI: &str = include_str!("../openapi.yaml");

/// `skip_serializing_if` for fields whose default is the type's default (`false`, `0`).
fn is_default<T: Default + PartialEq>(value: &T) -> bool {
    *value == T::default()
}

fn is_default_epsilon(value: &f64) -> bool {
    *value == 1e-6
}

#[cfg(test)]
mod tests {
    #[test]
    fn matcher_omits_default_epsilon() {
        // [CLIENT-66, SRV-51]
        for (input, expected) in [(None, None), (Some(1e-6), None), (Some(0.0), Some(0.0))] {
            let mut json = serde_json::json!({"path": "/n"});
            if let Some(epsilon) = input {
                json["epsilon"] = epsilon.into();
            }
            let matcher: crate::types::Matcher = serde_json::from_value(json).unwrap();
            let value = serde_json::to_value(matcher).unwrap();
            assert_eq!(value.get("epsilon").and_then(serde_json::Value::as_f64), expected);
        }
    }
}
