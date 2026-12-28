//! Strophe Spike 3 full harness app: the Rust root registered for the NSH
//! app in `harness-spike3/app`.

use nsh_core::prelude::*;

pub use spike3_core::app::Spike3App;

#[native_module("strophe/spike3")]
fn native(registry: &mut Registry) {
    registry.register::<Spike3App>();
}
