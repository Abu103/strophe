//! Strophe Spike 3 Verdict A Rust twin: minimal rail and sheet with no web
//! view.

use nsh_core::prelude::*;

pub use spike3_core::twin::RustTwin;

#[native_module("strophe/rust-twin")]
fn native(registry: &mut Registry) {
    registry.register::<RustTwin>();
}
