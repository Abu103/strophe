//! Runtime theme application and read-back through NSH's Rust token path.

use nsh_core::color::Rgba;
use nsh_core::element::{AdaptiveColor, set_tokens};
use nsh_base::theme;
use serde_json::{Value, json};

pub const INITIAL_SEED: &str = "#6750A4";
pub const CHANGED_SEED: &str = "#006A6A";

fn hsla_hex(c: nsh_core::color::Hsla) -> String {
    let rgba: Rgba = c.to_rgb();
    let r = (rgba.r.clamp(0.0, 1.0) * 255.0).round() as u8;
    let g = (rgba.g.clamp(0.0, 1.0) * 255.0).round() as u8;
    let b = (rgba.b.clamp(0.0, 1.0) * 255.0).round() as u8;
    format!("#{r:02x}{g:02x}{b:02x}")
}

fn adaptive_hex(c: AdaptiveColor) -> Value {
    json!({"light": hsla_hex(c.light), "dark": hsla_hex(c.dark)})
}

/// Applies the token set generated from `seed` through `nsh_core`'s Rust
/// token API (`set_tokens`, the Rust path documented in components.md).
pub fn apply_seed(seed: &str) -> Result<Value, String> {
    let json = md3::theme_json(seed)?;
    let parsed = nsh_base::Theme::from_json(&json).map_err(|e| format!("theme parse: {e}"))?;
    set_tokens(parsed.into_tokens());
    let expected = md3::role_map(seed, false)?;
    let expected_dark = md3::role_map(seed, true)?;
    Ok(json!({
        "seed": md3::hex_from_argb(md3::parse_hex(seed)?),
        "requested_light_primary": expected.get("primary"),
        "requested_dark_primary": expected_dark.get("primary"),
        "applied": true
    }))
}

/// Reads the tokens currently in effect through `nsh_base::theme()`.
pub fn read_theme() -> Value {
    let current = theme();
    json!({
        "primary": adaptive_hex(current.primary),
        "primary_foreground": adaptive_hex(current.primary_foreground),
        "secondary": adaptive_hex(current.secondary),
        "secondary_foreground": adaptive_hex(current.secondary_foreground),
        "background": adaptive_hex(current.background),
        "foreground": adaptive_hex(current.foreground),
        "surface": current.color("surface").map(adaptive_hex),
        "md3_primary_container": current.color("primary-container").map(adaptive_hex),
        "md3_surface_container_high": current.color("surface-container-high").map(adaptive_hex),
        "md3_outline_variant": current.color("outline-variant").map(adaptive_hex),
        "md3_inverse_primary": current.color("inverse-primary").map(adaptive_hex),
        "md3_shadow": current.color("shadow").map(adaptive_hex),
        "destructive": adaptive_hex(current.destructive),
        "ring": adaptive_hex(current.ring),
        "sidebar_ring": adaptive_hex(current.sidebar_ring),
        "chart_5": adaptive_hex(current.chart_5),
        "radius": current.radius.0,
    })
}
