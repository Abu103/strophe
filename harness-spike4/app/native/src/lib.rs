//! Strophe Spike 4 packaged NSH Android app: binds valid named profiles in
//! NSH web views (Rust encode profileName stream into the patched WebBox),
//! exercises rejection of Default, empty and null profile names, and drives
//! a small probe-server storage isolation sequence through the bound views.

use std::cell::RefCell;
use std::rc::Rc;
use std::time::{Instant, SystemTime, UNIX_EPOCH};

use nsh_base::theme;
use nsh_core::prelude::*;
use serde_json::{Value, json};

const ORIGIN: &str = "http://localhost:8750";

fn new_run_id() -> String {
    let millis = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis())
        .unwrap_or(0);
    format!("s4n{millis}")
}

#[derive(Clone, Copy)]
struct Ui {
    src_a: Signal<String>,
    src_b: Signal<String>,
    status: Signal<String>,
}

struct Runtime {
    start: Instant,
    run_id: String,
    profile_a: String,
    profile_b: String,
    step: usize,
    next_at_ms: u64,
    errors: Rc<RefCell<Vec<Value>>>,
    navs: Rc<RefCell<Vec<Value>>>,
    done: bool,
}

fn log_line(tag: &str, value: &Value) {
    match serde_json::to_string(value) {
        Ok(text) => log::info!(target: "spike4", "{tag} {text}"),
        Err(err) => log::error!(target: "spike4", "{tag} encode_failed={err}"),
    }
}

fn schedule_tick(runtime: Rc<RefCell<Runtime>>, ui: Ui) {
    let _ = request_animation_frame(move |_| {
        tick(&runtime, &ui);
        schedule_tick(runtime, ui);
    });
}

fn tick(runtime: &Rc<RefCell<Runtime>>, ui: &Ui) {
    let now = Instant::now();
    let mut st = runtime.borrow_mut();
    if st.done {
        return;
    }
    let elapsed = now.duration_since(st.start).as_millis() as u64;
    if elapsed < st.next_at_ms {
        return;
    }
    let run = st.run_id.clone();
    match st.step {
        0 => {
            log_line(
                "SPIKE4_APP_START",
                &json!({
                    "run": run,
                    "profile_a": st.profile_a,
                    "profile_b": st.profile_b,
                    "origin": ORIGIN
                }),
            );
            ui.status.set("probing A (unset)".to_owned());
            st.step = 1;
            st.next_at_ms = elapsed + 800;
        }
        1 => {
            ui.src_a.set(format!(
                "{ORIGIN}/probe?run={run}&slot=A&t={elapsed}"
            ));
            st.step = 2;
            st.next_at_ms = elapsed + 6000;
        }
        2 => {
            ui.status.set("setting A".to_owned());
            ui.src_a.set(format!("{ORIGIN}/set?run={run}&slot=A&t={elapsed}"));
            st.step = 3;
            st.next_at_ms = elapsed + 6000;
        }
        3 => {
            ui.status.set("probing B (unset)".to_owned());
            ui.src_b.set(format!(
                "{ORIGIN}/probe?run={run}&slot=B&t={elapsed}"
            ));
            st.step = 4;
            st.next_at_ms = elapsed + 6000;
        }
        4 => {
            ui.status.set("probing A (positive control)".to_owned());
            ui.src_a.set(format!(
                "{ORIGIN}/probe?run={run}&slot=A&t={elapsed}"
            ));
            st.step = 5;
            st.next_at_ms = elapsed + 6000;
        }
        5 => {
            ui.status.set("setting B".to_owned());
            ui.src_b.set(format!("{ORIGIN}/set?run={run}&slot=B&t={elapsed}"));
            st.step = 6;
            st.next_at_ms = elapsed + 6000;
        }
        6 => {
            ui.status.set("probing A (retains after B set)".to_owned());
            ui.src_a.set(format!(
                "{ORIGIN}/probe?run={run}&slot=A&t={elapsed}"
            ));
            st.step = 7;
            st.next_at_ms = elapsed + 6000;
        }
        7 => {
            ui.status.set("probing B (positive control)".to_owned());
            ui.src_b.set(format!(
                "{ORIGIN}/probe?run={run}&slot=B&t={elapsed}"
            ));
            st.step = 8;
            st.next_at_ms = elapsed + 6000;
        }
        8 => {
            let errors = st.errors.borrow().clone();
            let navs = st.navs.borrow().clone();
            log_line(
                "SPIKE4_APP_DONE",
                &json!({
                    "run": run,
                    "done": true,
                    "errors": errors.len(),
                    "nav_events": navs.len(),
                    "profile_a": st.profile_a,
                    "profile_b": st.profile_b
                }),
            );
            ui.status.set("done".to_owned());
            st.done = true;
        }
        _ => {
            st.done = true;
        }
    }
}

fn wire_callbacks(
    view: WebView,
    label: &'static str,
    errors: Rc<RefCell<Vec<Value>>>,
    navs: Rc<RefCell<Vec<Value>>>,
) -> WebView {
    let errors_cb = Rc::clone(&errors);
    let navs_cb = Rc::clone(&navs);
    view.on_error(move |message: &str| {
        let entry = json!({"view": label, "message": message});
        log_line("SPIKE4_APP_ERROR", &entry);
        if let Ok(mut list) = errors_cb.try_borrow_mut() {
            list.push(entry);
        }
    })
    .on_navigation_state_change(move |nav: &WebNavigation| {
        let entry = json!({"view": label, "url": nav.url, "title": nav.title, "loading": nav.loading});
        log_line("SPIKE4_APP_NAV", &entry);
        if let Ok(mut list) = navs_cb.try_borrow_mut() {
            list.push(entry);
        }
    })
}

#[component]
pub fn Spike4App() -> impl IntoElement {
    let run_id = new_run_id();
    let profile_a = format!("S4_{run_id}_A");
    let profile_b = format!("S4_{run_id}_B");
    let src_a = signal("about:blank".to_owned());
    let src_b = signal("about:blank".to_owned());
    let status = signal("starting Spike 4 packaged harness".to_owned());
    let ui = Ui { src_a, src_b, status };

    let errors = Rc::new(RefCell::new(Vec::<Value>::new()));
    let navs = Rc::new(RefCell::new(Vec::<Value>::new()));
    let runtime = Rc::new(RefCell::new(Runtime {
        start: Instant::now(),
        run_id,
        profile_a: profile_a.clone(),
        profile_b: profile_b.clone(),
        step: 0,
        next_at_ms: 800,
        errors: Rc::clone(&errors),
        navs: Rc::clone(&navs),
        done: false,
    }));
    schedule_tick(Rc::clone(&runtime), ui);

    let view_a = web_view(move || ui.src_a.get())
        .profile_name(profile_a.clone())
        .h(px(110.0))
        .bg(move || theme().muted);
    let view_a = wire_callbacks(view_a, "A", Rc::clone(&errors), Rc::clone(&navs));

    let view_b = web_view(move || ui.src_b.get())
        .profile_name(profile_b.clone())
        .h(px(110.0))
        .bg(move || theme().muted);
    let view_b = wire_callbacks(view_b, "B", Rc::clone(&errors), Rc::clone(&navs));

    let fail_default = web_view("about:blank".to_owned())
        .profile_name("Default")
        .h(px(30.0));
    let fail_default = wire_callbacks(
        fail_default,
        "default",
        Rc::clone(&errors),
        Rc::clone(&navs),
    );
    let fail_empty = web_view("about:blank".to_owned())
        .profile_name("")
        .h(px(30.0));
    let fail_empty = wire_callbacks(
        fail_empty,
        "empty",
        Rc::clone(&errors),
        Rc::clone(&navs),
    );
    // No profile_name prop: the fork encodes null and WebBox must reject it.
    let fail_null = web_view("about:blank".to_owned()).h(px(30.0));
    let fail_null = wire_callbacks(
        fail_null,
        "null",
        Rc::clone(&errors),
        Rc::clone(&navs),
    );

    view()
        .flex_1()
        .flex_col()
        .p(px(10.0))
        .gap(px(6.0))
        .bg(move || theme().background)
        .child(
            text("Strophe Spike 4 packaged runtime")
                .text_size(px(14.0))
                .font_weight(FontWeight::SEMIBOLD)
                .text_color(move || theme().foreground),
        )
        .child(
            text(move || ui.status.get())
                .text_size(px(11.0))
                .text_color(move || theme().muted_foreground),
        )
        .child(view_a)
        .child(view_b)
        .child(fail_default)
        .child(fail_empty)
        .child(fail_null)
}

#[native_module("strophe/spike4")]
fn native(registry: &mut Registry) {
    registry.register::<Spike4App>();
}
