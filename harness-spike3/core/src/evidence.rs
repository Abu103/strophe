//! Log and file evidence helpers. Evidence lines go to the `spike3` log
//! target (stderr on Windows, logcat tag `nsh` on Android); on Windows a
//! JSON document is also written to `SPIKE3_OUT`.

use std::path::PathBuf;

use serde_json::Value;

pub fn output_path() -> Option<PathBuf> {
    std::env::var_os("SPIKE3_OUT").map(PathBuf::from)
}

pub fn log_json(tag: &str, value: &Value) {
    match serde_json::to_string(value) {
        Ok(text) => log::info!(target: "spike3", "{tag} {text}"),
        Err(err) => log::error!(target: "spike3", "{tag} encode-failed: {err}"),
    }
}

pub fn log_text(tag: &str, text: &str) {
    log::info!(target: "spike3", "{tag} {text}");
}

pub fn write_evidence(name: &str, value: &Value) -> Result<(), String> {
    let dir = match output_path() {
        Some(path) => path,
        None => return Ok(()),
    };
    std::fs::create_dir_all(&dir)
        .map_err(|e| format!("cannot create {}: {e}", dir.display()))?;
    let path = dir.join(name);
    let text = serde_json::to_string_pretty(value).map_err(|e| format!("encode failed: {e}"))? + "\n";
    std::fs::write(&path, text).map_err(|e| format!("cannot write {}: {e}", path.display()))?;
    Ok(())
}

pub fn write_ready(path: &str, first_frame_ms: Option<u64>) {
    if let Some(parent) = std::path::Path::new(path).parent()
        && !parent.as_os_str().is_empty()
    {
        let _ = std::fs::create_dir_all(parent);
    }
    let text = format!("ready first_frame_ms={}\n", first_frame_ms.unwrap_or(0));
    let _ = std::fs::write(path, text);
}
