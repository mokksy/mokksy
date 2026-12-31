//! YAML (or JSON) stub file. Each entry of `stubs` is a stub in the admin API `Stub` format (it has `reply`).
//! File stubs are never scoped.
use crate::{registration, State};
use serde::Deserialize;

#[derive(Deserialize)]
struct File {
    // `stubs:` with no entries is YAML null
    #[serde(default)]
    stubs: Option<Vec<serde_json::Value>>,
}

/// Registers every stub of the file; stops at the first invalid one.
pub(crate) fn load(state: &State, yaml: &str) -> Result<(), String> {
    let file: File = serde_saphyr::from_str(yaml).map_err(|e| e.to_string())?;
    for (i, value) in file.stubs.into_iter().flatten().enumerate() {
        let label = value.get("name").and_then(|n| n.as_str()).map_or_else(|| format!("stubs[{i}]"), String::from);
        if value.get("reply").is_none() && value.get("respond").is_none() {
            return Err(format!("{label}: needs `reply`"));
        }
        let stub = serde_json::from_value(value).map_err(|e| format!("{label}: {e}"))?;
        registration::register(state, stub, None).map_err(|e| format!("{label}: {e}"))?;
    }
    Ok(())
}
