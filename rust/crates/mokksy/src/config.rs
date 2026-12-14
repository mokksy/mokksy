//! YAML (or JSON) stub file. Each entry of `stubs` is a stub in the admin API `Stub` format (it has `respond`).
//! File stubs are never scoped.
use crate::{registration, State};
use serde::Deserialize;

#[derive(Deserialize)]
struct File {
    #[serde(default)]
    stubs: Vec<serde_yaml::Value>,
}

/// Registers every stub of the file; stops at the first invalid one.
pub(crate) fn load(state: &State, yaml: &str) -> Result<(), String> {
    let file: File = serde_yaml::from_str(yaml).map_err(|e| e.to_string())?;
    for (i, mut value) in file.stubs.into_iter().enumerate() {
        value.apply_merge().map_err(|e| format!("stubs[{i}]: {e}"))?;
        let label = value.get("name").and_then(|n| n.as_str()).map_or_else(|| format!("stubs[{i}]"), String::from);
        if value.get("respond").is_none() {
            return Err(format!("{label}: needs `respond`"));
        }
        let stub = serde_yaml::from_value(value).map_err(|e| format!("{label}: {e}"))?;
        registration::register(state, stub, None).map_err(|e| format!("{label}: {e}"))?;
    }
    Ok(())
}
