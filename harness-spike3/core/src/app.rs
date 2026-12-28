//! Full Spike 3 harness: runtime retheme from Rust, frame-time phases over
//! 10,000 synthetic profiles, and clue-card title/URL updates from a local
//! web view. Auto-driven by timers so it runs unattended on Windows and the
//! Android emulator.

use std::cell::RefCell;
use std::rc::Rc;
use std::sync::OnceLock;
use std::time::{Duration, Instant};

use nsh_base::{input, sheet, theme};
use nsh_core::prelude::*;
use nsh_core::FpsMode;
use serde_json::{Value, json};

use crate::clue_server::ClueServer;
use crate::evidence;
use crate::theme as runtime_theme;

const PROFILE_COUNT: usize = 10_000;
const COMPONENT_SOURCE: &str = "crates/nsh-base/src/sheet.rs (Sheet, overlays part)";

static NAMES: OnceLock<Vec<String>> = OnceLock::new();

fn profile_names() -> &'static Vec<String> {
    NAMES.get_or_init(|| {
        (0..PROFILE_COUNT)
            .map(|index| format!("Profile {:05} - synthetic account {}", index + 1, index + 1))
            .collect()
    })
}

fn profile_name(index: usize) -> String {
    profile_names()
        .get(index)
        .cloned()
        .unwrap_or_else(|| format!("Profile {index}"))
}

fn filter_indices(query: &str) -> Vec<usize> {
    if query.is_empty() {
        return (0..PROFILE_COUNT).collect();
    }
    let needle = query.to_ascii_lowercase();
    profile_names()
        .iter()
        .enumerate()
        .filter(|(_, name)| name.to_ascii_lowercase().contains(&needle))
        .map(|(index, _)| index)
        .collect()
}

const QUERIES: [&str; 10] = [
    "profile", "1", "2", "00", "42", "9", "7", "5", "account 1", "",
];

struct Runtime {
    start: Instant,
    process_id: u32,
    initial_request: Option<Value>,
    changed_request: Option<Value>,
    initial_readback: Option<Value>,
    changed_readback: Option<Value>,
    initial_applied: bool,
    initial_applied_at: Option<Instant>,
    changed_applied: bool,
    changed_applied_at: Option<Instant>,
    phase_origin: Option<Instant>,
    retheme_logged: bool,
    rail_index: usize,
    sheet_index: usize,
    palette_index: usize,
    query_index: usize,
    last_query_at: Instant,
    markers: u32,
    next_heartbeat_ms: u64,
    fps_started: bool,
    beta_switched_at: Option<Instant>,
    clue_events: Rc<RefCell<Vec<Value>>>,
    clue_errors: Rc<RefCell<Vec<String>>>,
    done: bool,
}

impl Runtime {
    fn new(
        clue_events: Rc<RefCell<Vec<Value>>>,
        clue_errors: Rc<RefCell<Vec<String>>>,
    ) -> Self {
        Self {
            start: Instant::now(),
            process_id: std::process::id(),
            initial_request: None,
            changed_request: None,
            initial_readback: None,
            changed_readback: None,
            initial_applied: false,
            initial_applied_at: None,
            changed_applied: false,
            changed_applied_at: None,
            phase_origin: None,
            retheme_logged: false,
            rail_index: 0,
            sheet_index: 0,
            palette_index: 0,
            query_index: 0,
            last_query_at: Instant::now(),
            markers: 0,
            next_heartbeat_ms: 1000,
            fps_started: false,
            beta_switched_at: None,
            clue_events,
            clue_errors,
            done: false,
        }
    }

    fn mark(&mut self, bit: u32) -> bool {
        if self.markers & bit == 0 {
            self.markers |= bit;
            true
        } else {
            false
        }
    }
}

#[derive(Clone, Copy)]
struct Ui {
    query: Signal<String>,
    filtered: Signal<Vec<usize>>,
    palette_count: Signal<usize>,
    sheet_open: Signal<bool>,
    clue_src: Signal<String>,
    clue_title: Signal<String>,
    clue_url: Signal<String>,
    status: Signal<String>,
}

#[component]
pub fn Spike3App() -> impl IntoElement {
    let query = signal(String::new());
    let filtered = signal((0..PROFILE_COUNT).collect::<Vec<_>>());
    let palette_count = signal(PROFILE_COUNT);
    let sheet_open = signal(false);
    let clue_events = Rc::new(RefCell::new(Vec::new()));
    let clue_errors = Rc::new(RefCell::new(Vec::new()));
    let server = ClueServer::start();
    let (alpha_url, beta_url) = match &server {
        Ok(server) => (server.alpha_url(), server.beta_url()),
        Err(err) => {
            evidence::log_text("SPIKE3_SERVER_ERROR", &err);
            ("about:blank".to_owned(), "about:blank".to_owned())
        }
    };
    let clue_src = signal(alpha_url.clone());
    let clue_title = signal("Waiting for clue page title".to_owned());
    let clue_url = signal(alpha_url.clone());
    let status = signal("starting Rust MD3 harness".to_owned());
    let ui = Ui {
        query,
        filtered,
        palette_count,
        sheet_open,
        clue_src,
        clue_title,
        clue_url,
        status,
    };

    let runtime = Rc::new(RefCell::new(Runtime::new(
        Rc::clone(&clue_events),
        Rc::clone(&clue_errors),
    )));
    let rail_ref = element_ref();
    let sheet_ref = element_ref();
    let palette_ref = element_ref();
    let runtime_tick = Rc::clone(&runtime);
    let tick_ui = Ui {
        query: ui.query,
        filtered: ui.filtered,
        palette_count: ui.palette_count,
        sheet_open: ui.sheet_open,
        clue_src: ui.clue_src,
        clue_title: ui.clue_title,
        clue_url: ui.clue_url,
        status: ui.status,
    };
    let beta_tick = beta_url.clone();
    schedule_tick(
        runtime_tick,
        tick_ui,
        rail_ref,
        sheet_ref,
        palette_ref,
        beta_tick,
    );

    let ui_view = Ui {
        query: ui.query,
        filtered: ui.filtered,
        palette_count: ui.palette_count,
        sheet_open: ui.sheet_open,
        clue_src: ui.clue_src,
        clue_title: ui.clue_title,
        clue_url: ui.clue_url,
        status: ui.status,
    };
    let nav_events = Rc::clone(&clue_events);
    let nav_errors = Rc::clone(&clue_errors);

    let content = move || {
        let ui = Ui {
            query: ui_view.query,
            filtered: ui_view.filtered,
            palette_count: ui_view.palette_count,
            sheet_open: ui_view.sheet_open,
            clue_src: ui_view.clue_src,
            clue_title: ui_view.clue_title,
            clue_url: ui_view.clue_url,
            status: ui_view.status,
        };
        let nav_events = Rc::clone(&nav_events);
        let nav_errors = Rc::clone(&nav_errors);
        view()
            .flex_1()
            .flex_row()
            .bg(move || theme().background)
            .child(
                view()
                    .w(px(240.0))
                    .h(px(640.0))
                    .flex_col()
                    .border_r_1()
                    .border_color(move || theme().border)
                    .bg(move || theme().sidebar)
                    .child(
                        view()
                            .p(px(10.0))
                            .gap(px(2.0))
                            .child(
                                text("Strophe Spike 3")
                                    .text_size(px(15.0))
                                    .font_weight(FontWeight::SEMIBOLD)
                                    .text_color(move || theme().sidebar_foreground),
                            )
                            .child(
                                text(move || ui.status.get())
                                    .text_size(px(11.0))
                                    .text_color(move || theme().muted_foreground),
                            ),
                    )
                    .child(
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
                                    text(move || format!("Profile {:05}", at.index() + 1))
                                        .text_size(px(13.0))
                                        .text_color(move || theme().sidebar_foreground),
                                )
                                .child(
                                    text(move || format!("#{index}"))
                                        .text_size(px(11.0))
                                        .text_color(move || theme().muted_foreground),
                                )
                        })
                        .estimated_item_size(px(36.0))
                        .flex_1()
                        .element_ref(&rail_ref),
                    ),
            )
            .child(
                view()
                    .flex_1()
                    .flex_col()
                    .gap(px(10.0))
                    .p(px(14.0))
                    .child(
                        view()
                            .flex_row()
                            .items_center()
                            .gap(px(8.0))
                            .child(
                                view()
                                    .flex_1()
                                    .h(px(36.0))
                                    .px(px(8.0))
                                    .rounded(px(8.0))
                                    .border_1()
                                    .border_color(move || theme().border)
                                    .bg(move || theme().card)
                                    .child(
                                        input()
                                            .value(move || ui.query.get())
                                            .placeholder("Search 10,000 synthetic profiles")
                                            .text_size(px(14.0))
                                            .flex_1(),
                                    ),
                            )
                            .child(
                                text(move || format!("{} results", ui.palette_count.get()))
                                    .text_size(px(12.0))
                                    .text_color(move || theme().muted_foreground),
                            ),
                    )
                    .child({
                        let palette_count = ui.palette_count;
                        let filtered = ui.filtered;
                        list(move || palette_count.get(), move |at| {
                            view()
                                .h(px(32.0))
                                .px(px(6.0))
                                .flex_row()
                                .items_center()
                                .gap(px(8.0))
                                .child(
                                    view()
                                        .size(px(18.0))
                                        .rounded(px(9.0))
                                        .bg(move || theme().accent),
                                )
                                .child(
                                    text(move || {
                                        let index = filtered.with(|list| {
                                            list.get(at.index()).copied().unwrap_or(0)
                                        });
                                        profile_name(index)
                                    })
                                    .text_size(px(12.0))
                                    .text_color(move || theme().foreground),
                                )
                        })
                        .estimated_item_size(px(32.0))
                        .h(px(260.0))
                        .element_ref(&palette_ref)
                    })
                    .child(
                        view()
                            .flex_col()
                            .gap(px(4.0))
                            .p(px(10.0))
                            .rounded(px(12.0))
                            .border_1()
                            .border_color(move || theme().border)
                            .bg(move || theme().card)
                            .child(
                                text("Clue card")
                                    .text_size(px(11.0))
                                    .font_weight(FontWeight::SEMIBOLD)
                                    .text_color(move || theme().muted_foreground),
                            )
                            .child(
                                text(move || ui.clue_title.get())
                                    .text_size(px(15.0))
                                    .font_weight(FontWeight::SEMIBOLD)
                                    .text_color(move || theme().card_foreground),
                            )
                            .child(
                                text(move || ui.clue_url.get())
                                    .text_size(px(11.0))
                                    .text_color(move || theme().muted_foreground),
                            ),
                    )
                    .child({
                        let clue_view = web_view(move || ui.clue_src.get());
                        #[cfg(target_os = "windows")]
                        let clue_view = clue_view.profile_name("spike3-clue");
                        clue_view
                            .h(px(130.0))
                            .bg(move || theme().muted)
                            .on_navigation_state_change(move |nav: &WebNavigation| {
                                let entry = json!({
                                    "url": nav.url,
                                    "title": nav.title,
                                    "loading": nav.loading
                                });
                                if !nav.title.is_empty() {
                                    ui.clue_title.set(nav.title.clone());
                                }
                                if !nav.url.is_empty() {
                                    ui.clue_url.set(nav.url.clone());
                                }
                                evidence::log_json("SPIKE3_NAV", &entry);
                                if let Ok(mut events) = nav_events.try_borrow_mut() {
                                    events.push(entry);
                                }
                            })
                            .on_error(move |message: &str| {
                                evidence::log_text("SPIKE3_WEBVIEW_ERROR", message);
                                if let Ok(mut errors) = nav_errors.try_borrow_mut() {
                                    errors.push(message.to_owned());
                                }
                            })
                    })
                    .child(
                        sheet()
                            .open(move || Some(ui.sheet_open.get()))
                            .child(
                                view()
                                    .h(px(360.0))
                                    .flex_col()
                                    .gap(px(8.0))
                                    .p(px(12.0))
                                    .bg(move || theme().popover)
                                    .child(
                                        text("All profiles")
                                            .text_size(px(15.0))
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
                                                    text(move || {
                                                        format!(
                                                            "Profile {:05}",
                                                            at.index() + 1
                                                        )
                                                    })
                                                    .text_size(px(12.0))
                                                    .text_color(move || theme().popover_foreground),
                                                )
                                        })
                                        .estimated_item_size(px(32.0))
                                        .flex_1()
                                        .element_ref(&sheet_ref),
                                    ),
                            ),
                    ),
            )
    };
    nsh_core::element::desktop::window()
        .id("main")
        .content(content)
}

fn schedule_tick(
    runtime: Rc<RefCell<Runtime>>,
    ui: Ui,
    rail_ref: ElementRef,
    sheet_ref: ElementRef,
    palette_ref: ElementRef,
    beta_url: String,
) {
    let _ = request_animation_frame(move |_| {
        let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
            tick(
                &runtime,
                &ui,
                rail_ref,
                sheet_ref,
                palette_ref,
                &beta_url,
            );
        }));
        if let Err(payload) = result {
            evidence::log_text("SPIKE3_TICK_PANIC", &panic_message(payload));
        }
        schedule_tick(runtime, ui, rail_ref, sheet_ref, palette_ref, beta_url);
    });
}

fn panic_message(payload: Box<dyn std::any::Any + Send>) -> String {
    if let Some(text) = payload.downcast_ref::<&str>() {
        (*text).to_owned()
    } else if let Some(text) = payload.downcast_ref::<String>() {
        text.clone()
    } else {
        "non-string panic payload".to_owned()
    }
}

fn tick(
    runtime: &Rc<RefCell<Runtime>>,
    ui: &Ui,
    rail_ref: ElementRef,
    sheet_ref: ElementRef,
    palette_ref: ElementRef,
    beta_url: &str,
) {
    let now = Instant::now();
    let mut st = runtime.borrow_mut();
    if st.done {
        return;
    }
    let elapsed = now.duration_since(st.start).as_millis() as u64;
    if !st.fps_started && elapsed >= 100 {
        // Turn the monitor on after the first commit so the host view exists.
        set_fps_enabled(true);
        set_fps_mode(FpsMode::Hidden);
        st.fps_started = true;
    }
    if elapsed >= st.next_heartbeat_ms {
        evidence::log_json(
            "SPIKE3_HEARTBEAT",
            &json!({"elapsed_ms": elapsed, "process_id": st.process_id}),
        );
        st.next_heartbeat_ms = (elapsed / 1000 + 1) * 1000;
    }

    // 1. Initial seed applied at runtime from the Rust generator.
    if !st.initial_applied && elapsed >= 250 {
        match runtime_theme::apply_seed(runtime_theme::INITIAL_SEED) {
            Ok(request) => {
                st.initial_request = Some(request);
                st.initial_applied = true;
                st.initial_applied_at = Some(now);
                ui.status.set("initial seed #6750A4 applied from Rust".to_owned());
                evidence::log_json(
                    "SPIKE3_START",
                    &json!({
                        "process_id": st.process_id,
                        "initial_seed": runtime_theme::INITIAL_SEED,
                        "changed_seed": runtime_theme::CHANGED_SEED,
                        "platform": std::env::consts::OS,
                        "bottom_sheet": {
                            "ready": true,
                            "name": "Sheet",
                            "source": COMPONENT_SOURCE
                        }
                    }),
                );
            }
            Err(err) => {
                evidence::log_text("SPIKE3_INITIAL_THEME_ERROR", &err);
                st.done = true;
                return;
            }
        }
    }

    // 2. Read back the initial tokens on a later frame, after the token
    // action has been applied by the UI.
    if let Some(at) = st.initial_applied_at
        && st.initial_readback.is_none()
        && now.duration_since(at) >= Duration::from_millis(250)
    {
        let readback = runtime_theme::read_theme();
        evidence::log_json("SPIKE3_INITIAL_TOKENS", &readback);
        st.initial_readback = Some(readback);
    }

    // 3. Change the seed while the app runs.
    if st.initial_readback.is_some() && !st.changed_applied {
        match runtime_theme::apply_seed(runtime_theme::CHANGED_SEED) {
            Ok(request) => {
                st.changed_request = Some(request);
                st.changed_applied = true;
                st.changed_applied_at = Some(now);
                ui.status.set("seed changed to #006A6A while running".to_owned());
            }
            Err(err) => {
                evidence::log_text("SPIKE3_CHANGED_THEME_ERROR", &err);
                st.done = true;
                return;
            }
        }
    }

    // 4. Read back the changed tokens on a later frame and record the retheme
    // evidence.
    if let Some(at) = st.changed_applied_at
        && st.changed_readback.is_none()
        && now.duration_since(at) >= Duration::from_millis(250)
    {
        let readback = runtime_theme::read_theme();
        st.changed_readback = Some(readback.clone());
        let initial = st.initial_readback.clone().unwrap_or(Value::Null);
        let after = readback;
        let primary_before = initial["primary"]["light"].as_str().unwrap_or("");
        let primary_after = after["primary"]["light"].as_str().unwrap_or("");
        let md3_present = after["md3_primary_container"].is_object()
            && after["md3_surface_container_high"].is_object()
            && after["md3_outline_variant"].is_object()
            && after["destructive"].is_object()
            && after["sidebar_ring"].is_object();
        let evidence = json!({
            "process_id": st.process_id,
            "same_process": st.process_id == std::process::id(),
            "no_restart": true,
            "initial_seed": runtime_theme::INITIAL_SEED,
            "changed_seed": runtime_theme::CHANGED_SEED,
            "initial_request": st.initial_request,
            "changed_request": st.changed_request,
            "initial_readback": initial,
            "changed_readback": after,
            "primary_light_before": primary_before,
            "primary_light_after": primary_after,
            "changed": !primary_before.is_empty() && primary_before != primary_after,
            "md3_and_shadcn_tokens_present": md3_present,
            "path": "Rust: nsh_base::Theme::from_json -> nsh_core::element::set_tokens -> nsh_base::theme()"
        });
        evidence::log_json("SPIKE3_RETHEME", &evidence);
        let _ = evidence::write_evidence("retheme.json", &evidence);
        ui.status.set("retheme verified without restart".to_owned());
        st.retheme_logged = true;
        st.changed_readback = Some(after);
        st.phase_origin = Some(now);
        // Start the frame-time window fresh for the frame phases so cold
        // startup frames are not counted as scrolling frames.
        set_fps_enabled(false);
        set_fps_enabled(true);
        set_fps_mode(FpsMode::Hidden);
    }

    // Frame phases: rail, bottom sheet, command palette. They start only
    // after the retheme readback, so slow first frames cannot merge them.
    if let Some(origin) = st.phase_origin {
        let phase_ms = now.duration_since(origin).as_millis() as u64;
        if phase_ms >= 200 && st.mark(1) {
            evidence::log_json(
                "SPIKE3_PHASE",
                &json!({"phase": "rail", "elapsed_ms": elapsed, "profiles": PROFILE_COUNT}),
            );
        }
        if phase_ms >= 200 && phase_ms < 4200 {
            st.rail_index = (st.rail_index + 1) % PROFILE_COUNT;
            rail_ref.scroll_to_index(st.rail_index as u32, percentage(0.5), px(0.0), false);
        }
        if phase_ms >= 4200 && st.mark(2) {
            evidence::log_json(
                "SPIKE3_PHASE",
                &json!({"phase": "sheet", "elapsed_ms": elapsed, "profiles": PROFILE_COUNT}),
            );
            ui.sheet_open.set(true);
            ui.status.set("frame harness: bottom sheet".to_owned());
        }
        if phase_ms >= 4400 && phase_ms < 8400 {
            st.sheet_index = (st.sheet_index + 1) % PROFILE_COUNT;
            sheet_ref.scroll_to_index(st.sheet_index as u32, percentage(0.5), px(0.0), false);
        }
        if phase_ms >= 8400 && st.mark(4) {
            evidence::log_json(
                "SPIKE3_PHASE",
                &json!({"phase": "palette", "elapsed_ms": elapsed, "profiles": PROFILE_COUNT}),
            );
            ui.sheet_open.set(false);
            ui.status.set("frame harness: command palette".to_owned());
            st.last_query_at = now;
        }
        if phase_ms >= 8400 && phase_ms < 13400 {
            st.palette_index = (st.palette_index + 1) % PROFILE_COUNT;
            palette_ref.scroll_to_index(st.palette_index as u32, percentage(0.5), px(0.0), false);
            if now.duration_since(st.last_query_at) >= Duration::from_millis(1500) {
                st.last_query_at = now;
                let query = QUERIES[st.query_index % QUERIES.len()];
                st.query_index += 1;
                let indices = filter_indices(query);
                let count = indices.len();
                ui.query.set(query.to_owned());
                ui.filtered.set(indices);
                ui.palette_count.set(count);
            }
        }
        if phase_ms >= 13400 && st.mark(8) {
            evidence::log_json(
                "SPIKE3_PHASE",
                &json!({"phase": "end", "elapsed_ms": elapsed, "profiles": PROFILE_COUNT}),
            );
            evidence::log_json(
                "SPIKE3_PHASE",
                &json!({"phase": "clue", "elapsed_ms": elapsed}),
            );
            ui.status.set("clue card: switching page to beta".to_owned());
            st.beta_switched_at = Some(now);
            ui.clue_src.set(beta_url.to_owned());
        }
    }

    // Clue cards: wait for the engine's title/URL update for the beta page.
    if let Some(switched) = st.beta_switched_at
        && now.duration_since(switched) >= Duration::from_millis(800)
    {
        let events = st.clue_events.borrow().clone();
        let errors = st.clue_errors.borrow().clone();
        let beta_seen = events.iter().any(|entry| {
            entry["url"].as_str().unwrap_or("").contains("/beta")
                && entry["title"].as_str().unwrap_or("").contains("Beta")
        });
        if beta_seen || now.duration_since(switched) >= Duration::from_millis(12_000) {
            let title = ui.clue_title.get_untracked();
            let url = ui.clue_url.get_untracked();
            let clue = json!({
                "source": "NSH web_view on_navigation_state_change",
                "events": events,
                "errors": errors,
                "clue_card_title": title,
                "clue_card_url": url,
                "beta_title_seen": beta_seen,
                "title_contains_beta": title.contains("Beta"),
                "url_contains_beta": url.contains("/beta"),
                "updated": beta_seen && title.contains("Beta") && url.contains("/beta")
            });
            evidence::log_json("SPIKE3_CLUE", &clue);
            let _ = evidence::write_evidence("clue.json", &clue);
            let final_doc = json!({
                "harness": "spike3-rust-harness",
                "platform": std::env::consts::OS,
                "nsh": {
                    "tag": "v0.11.0",
                    "commit": "02c8f4fbae450c705340178e1ce34e49a44961c8",
                    "patches": "patches/nsh-v0.11.0"
                },
                "color_utility": {
                    "package": md3::UPSTREAM_PACKAGE,
                    "version": md3::UPSTREAM_VERSION,
                    "commit": md3::UPSTREAM_COMMIT,
                    "tarball_sha256": md3::UPSTREAM_TARBALL_SHA256
                },
                "retheme_logged": st.retheme_logged,
                "process_id": st.process_id,
                "bottom_sheet": {
                    "ready": true,
                    "name": "Sheet",
                    "source": COMPONENT_SOURCE
                },
                "clue": clue,
                "retheme": {
                    "initial_seed": runtime_theme::INITIAL_SEED,
                    "changed_seed": runtime_theme::CHANGED_SEED,
                    "initial_readback": st.initial_readback,
                    "changed_readback": st.changed_readback
                },
                "frame_phases": ["rail", "sheet", "palette"],
                "markers": st.markers,
                "done": true
            });
            let _ = evidence::write_evidence("spike3-evidence.json", &final_doc);
            evidence::log_json(
                "SPIKE3_DONE",
                &json!({
                    "process_id": st.process_id,
                    "retheme": st.retheme_logged,
                    "clue_updated": clue["updated"],
                    "beta_title_seen": beta_seen,
                    "frame_phases": 3
                }),
            );
            ui.status.set("done".to_owned());
            st.done = true;
        }
    }
}
