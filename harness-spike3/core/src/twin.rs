//! Minimal Rust shell for Verdict A: a 10,000-profile rail and a bottom
//! sheet, no web view, with a first-frame ready-file marker.

use std::sync::atomic::{AtomicBool, Ordering};
use std::time::Duration;

use nsh_base::{sheet, theme};
use nsh_core::prelude::*;

use crate::evidence;

const PROFILE_COUNT: usize = 10_000;

fn profile_name(index: usize) -> String {
    format!("Profile {:05}", index + 1)
}

fn rail_list() -> impl IntoElement {
    list(PROFILE_COUNT, |at| {
        let index = at.index();
        view()
            .h(px(36.0))
            .px(px(8.0))
            .flex_row()
            .items_center()
            .gap(px(8.0))
            .child(
                view()
                    .size(px(22.0))
                    .rounded(px(11.0))
                    .bg(move || theme().primary),
            )
            .child(
                text(move || profile_name(at.index()))
                    .text_size(px(13.0))
                    .text_color(move || theme().foreground),
            )
            .child(
                text(move || format!("#{index}"))
                    .text_size(px(11.0))
                    .text_color(move || theme().muted_foreground),
            )
    })
    .estimated_item_size(px(36.0))
    .flex_1()
}

fn sheet_body() -> impl IntoElement {
    view()
        .h(px(380.0))
        .flex_col()
        .gap(px(8.0))
        .p(px(12.0))
        .bg(move || theme().popover)
        .child(
            text("Profiles")
                .text_size(px(16.0))
                .font_weight(FontWeight::SEMIBOLD)
                .text_color(move || theme().popover_foreground),
        )
        .child(
            list(PROFILE_COUNT, |at| {
                view()
                    .h(px(32.0))
                    .px(px(4.0))
                    .flex_row()
                    .items_center()
                    .gap(px(8.0))
                    .child(
                        view()
                            .size(px(18.0))
                            .rounded(px(9.0))
                            .bg(move || theme().secondary),
                    )
                    .child(
                        text(move || profile_name(at.index()))
                            .text_size(px(12.0))
                            .text_color(move || theme().popover_foreground),
                    )
            })
            .estimated_item_size(px(32.0))
            .flex_1(),
        )
}

#[component]
pub fn RustTwin() -> impl IntoElement {
    // Enable the performance monitor only when asked, not for the cold-start
    // measurement; the module's own 1 s log lines are not needed here.
    let _ = set_fps_enabled(false);
    static READY_SCHEDULED: AtomicBool = AtomicBool::new(false);
    if !READY_SCHEDULED.swap(true, Ordering::SeqCst) {
        let _ = set_timeout(Duration::from_millis(0), move || {
            request_animation_frame(move |_| {
                let elapsed = crate::time::millis_since_process_start();
                if let Ok(path) = std::env::var("SPIKE3_READY_FILE") {
                    evidence::write_ready(&path, elapsed);
                }
                evidence::log_text(
                    "SPIKE3_TWIN_READY",
                    &format!("first_frame_ms={}", elapsed.unwrap_or(0)),
                );
            });
        });
    }
    let content = move || {
        view()
            .flex_1()
            .flex_row()
            .bg(move || theme().background)
            .child(
                view()
                    .w(px(230.0))
                    .flex_col()
                    .border_r_1()
                    .border_color(move || theme().border)
                    .bg(move || theme().sidebar)
                    .child(
                        text("Strophe profiles")
                            .text_size(px(14.0))
                            .font_weight(FontWeight::SEMIBOLD)
                            .text_color(move || theme().sidebar_foreground)
                            .p(px(10.0)),
                    )
                    .child(rail_list()),
            )
            .child(
                view()
                    .flex_1()
                    .flex_col()
                    .p(px(16.0))
                    .gap(px(8.0))
                    .child(
                        text("Strophe Spike 3 | Rust shell | 10,000 profiles")
                            .text_size(px(18.0))
                            .font_weight(FontWeight::SEMIBOLD)
                            .text_color(move || theme().foreground),
                    )
                    .child(
                        text("Rail and bottom sheet are rendered from the Rust MD3 token set.")
                            .text_size(px(13.0))
                            .text_color(move || theme().muted_foreground),
                    )
                    .child(
                        sheet()
                            .open(move || Some(true))
                            .child(sheet_body()),
                    ),
            )
    };
    nsh_core::element::desktop::window()
        .id("main")
        .content(content)
}
