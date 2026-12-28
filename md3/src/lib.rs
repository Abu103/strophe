//! MD3 token generation in pure Rust: a pinned port of Google's
//! material-color-utilities 0.4.0 (commit
//! eeaf82b8e11bf20f6d8da7c76336575b69e79e01, npm tarball sha256
//! 2f0b759749846357dd2d9ce0e1d5e8071e5b51bda24178b3d24ba75afa7f723d).
//!
//! From a seed color it emits the TonalSpot light and dark MD3 color roles
//! (2021 spec, standard contrast), the shadcn/ui token names mapped onto them
//! as an NSH theme file, the 15 M3 type styles, the shape scale and the
//! standard/expressive spring motion schemes. It has no NSH dependency.

mod cam16;
mod color;
mod dynamic;
mod hct;
mod hct_solver;
mod palette;
mod tables;
mod tokens;

pub use color::{argb_from_rgb, blue_from_argb, green_from_argb, red_from_argb};
pub use hct::Hct;
pub use palette::TonalPalette;
pub use tokens::{
    UPSTREAM_COMMIT, UPSTREAM_PACKAGE, UPSTREAM_TARBALL_SHA256, UPSTREAM_VERSION,
    full_tokens_json, hex_from_argb, palette_key_color, parse_hex, role_map, scheme_json,
    theme_json, theme_json_value,
};

/// Alias kept so callers that only want the MD3 role document can read clearly.
pub fn md3_roles_json(seed: &str) -> Result<serde_json::Value, String> {
    scheme_json(seed)
}
