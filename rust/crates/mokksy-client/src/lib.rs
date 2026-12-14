//! Types (`types::*`) and a `Client` generated at build time from `openapi.yaml`.
#![allow(clippy::all, missing_docs, unused_imports, dead_code)]
include!(concat!(env!("OUT_DIR"), "/admin.rs"));

/// `skip_serializing_if` for fields whose default is the type's default (`false`, `0`).
fn is_default<T: Default + PartialEq>(value: &T) -> bool {
    *value == T::default()
}

fn is_default_epsilon(value: &Option<f64>) -> bool {
    value.is_none_or(|v| v == 1e-6)
}

#[cfg(test)]
mod tests {
    #[test]
    fn matcher_omits_default_epsilon() {
        // [CLIENT-66, SRV-51]
        for (epsilon, expected) in [(None, None), (Some(1e-6), None), (Some(0.0), Some(0.0))] {
            let matcher: crate::types::Matcher =
                serde_json::from_value(serde_json::json!({"path": "/n", "epsilon": epsilon})).unwrap();
            let value = serde_json::to_value(matcher).unwrap();
            assert_eq!(value.get("epsilon").and_then(serde_json::Value::as_f64), expected);
        }
    }
}
