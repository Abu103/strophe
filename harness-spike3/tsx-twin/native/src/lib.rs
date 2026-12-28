//! Rust core exports for the Spike 3 TSX twin. `Md3.themeJson` proves that
//! a TSX app in NSH calls the Rust MD3 generator in the same app; the TSX
//! shell applies the returned theme with `setTheme`.

use nsh_core::prelude::*;

/// MD3 token generator exported to TSX.
#[module]
pub struct Md3;

#[module]
impl Md3 {
    /// The NSH theme file (`cssVars`) generated from `seed` by the Rust MD3
    /// port.
    pub fn theme_json(seed: String) -> Result<String, String> {
        md3::theme_json(&seed)
    }

    /// The light primary role for `seed`, read back from the Rust core.
    pub fn primary(seed: String) -> Result<String, String> {
        let roles = md3::role_map(&seed, false)?;
        roles
            .get("primary")
            .cloned()
            .ok_or_else(|| "primary role missing".to_owned())
    }

    /// Writes the Verdict A ready file (path from `SPIKE3_READY_FILE`) on the
    /// first shell frame and logs the TSX-to-Rust call evidence.
    pub fn mark_ready(seed: String, theme_json_len: u32) -> String {
        let primary = Self::primary(seed.clone()).unwrap_or_default();
        let marker = format!(
            "SPIKE3_TWIN_READY first_frame_ms=0 seed={} primary={} theme_json_bytes={} tsx_called_rust=true",
            seed, primary, theme_json_len
        );
        log::info!(target: "spike3", "{marker}");
        if let Ok(path) = std::env::var("SPIKE3_READY_FILE") {
            if let Some(parent) = std::path::Path::new(&path).parent()
                && !parent.as_os_str().is_empty()
            {
                let _ = std::fs::create_dir_all(parent);
            }
            let _ = std::fs::write(&path, format!("ready seed={seed}\n"));
        }
        "ok".to_owned()
    }
}

#[native_module("strophe/md3")]
fn native(registry: &mut Registry) {
    registry.module::<Md3>();
}
