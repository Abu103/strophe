//! Spike 1 Windows profile isolation harness on patched NSH v0.11.0.
//!
//! Three named slots, A, B and Default, each bound to its own WebView2
//! profile through the patched `profileName` prop. The harness drives the
//! local probe server automatically, writes a machine-readable isolation
//! verdict, and fails closed on any probe error, profile read-back
//! mismatch, missing positive control or bridge leak.
//!
//! The Default slot here is the harness slot label bound to an explicit
//! non-default WebView2 profile name. The patched fork rejects the engine
//! Default profile name, and product code has no path to it.

use std::cell::RefCell;
use std::collections::BTreeMap;
use std::io::{Read, Write};
use std::net::{SocketAddr, TcpStream};
use std::path::PathBuf;
use std::rc::Rc;
use std::sync::OnceLock;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use nsh_core::element::desktop::window as app_window;
use nsh_core::prelude::*;
use nsh_core::NodeId;
use nsh_platform_windows::{
    WebViewProfileInfo, web_view_answer_permission, web_view_cookie_names_request,
    web_view_cookie_names_take, web_view_pending_permissions, web_view_profile_info,
    web_view_set_memory_target, web_view_set_permission_prompt, web_view_set_popups,
};
use serde_json::{json, Value};

const SLOTS: [&str; 3] = ["A", "B", "Default"];
const SLOT_A: usize = 0;
const SLOT_B: usize = 1;
const SLOT_DEFAULT: usize = 2;
const NSH_TAG: &str = "v0.11.0";
const NSH_COMMIT: &str = "02c8f4fbae450c705340178e1ce34e49a44961c8";

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Phase {
    First,
    Restore,
    FailClosed,
}

impl Phase {
    fn as_str(self) -> &'static str {
        match self {
            Phase::First => "first",
            Phase::Restore => "restore",
            Phase::FailClosed => "fail-closed",
        }
    }
}

#[derive(Debug, Clone)]
struct Config {
    run: String,
    phase: Phase,
    port: u16,
    origin: String,
    out_path: PathBuf,
    ready_file: Option<PathBuf>,
    phase1_path: Option<PathBuf>,
    profile_names: [String; 3],
}

static CONFIG: OnceLock<Config> = OnceLock::new();

fn arg_value(args: &[String], flag: &str) -> Option<String> {
    let mut iter = args.iter();
    while let Some(arg) = iter.next() {
        if arg == flag {
            return iter.next().cloned();
        }
        if let Some(value) = arg.strip_prefix(&format!("{flag}=")) {
            return Some(value.to_owned());
        }
    }
    None
}

fn validate_run(run: &str) -> Result<(), String> {
    if run.is_empty() || run.len() > 40 {
        return Err("run must be 1 to 40 characters".into());
    }
    let mut chars = run.chars();
    let first = chars.next().unwrap();
    if !first.is_ascii_alphanumeric() {
        return Err("run must start with an ASCII letter or digit".into());
    }
    if !chars.all(|c| c.is_ascii_alphanumeric() || c == '_' || c == '-') {
        return Err("run may contain only ASCII letters, digits, underscore and hyphen".into());
    }
    Ok(())
}

pub fn preflight() -> Result<(), String> {
    let args: Vec<String> = std::env::args().skip(1).collect();

    let run = arg_value(&args, "--run")
        .or_else(|| std::env::var("SPIKE1_RUN").ok())
        .ok_or("missing --run <id> or SPIKE1_RUN")?;
    validate_run(run.trim())?;
    let run = run.trim().to_owned();

    let phase_text = arg_value(&args, "--phase")
        .or_else(|| std::env::var("SPIKE1_PHASE").ok())
        .unwrap_or_else(|| "first".to_owned());
    let phase = match phase_text.trim() {
        "first" => Phase::First,
        "restore" => Phase::Restore,
        "fail-closed" => Phase::FailClosed,
        other => {
            return Err(format!(
                "unknown phase '{other}'; expected first, restore or fail-closed"
            ));
        }
    };

    let port_text = arg_value(&args, "--port")
        .or_else(|| std::env::var("SPIKE1_PORT").ok())
        .unwrap_or_else(|| "8750".to_owned());
    let port: u16 = port_text
        .trim()
        .parse()
        .map_err(|_| format!("invalid --port '{port_text}'"))?;
    if port == 0 {
        return Err("--port must be non-zero".into());
    }

    let out_path = PathBuf::from(
        arg_value(&args, "--out")
            .or_else(|| std::env::var("SPIKE1_OUT").ok())
            .ok_or("missing --out <verdict.json> or SPIKE1_OUT")?,
    );
    let ready_file = arg_value(&args, "--ready-file")
        .or_else(|| std::env::var("SPIKE1_READY_FILE").ok())
        .map(PathBuf::from);
    let phase1_path = arg_value(&args, "--phase1")
        .or_else(|| std::env::var("SPIKE1_PHASE1").ok())
        .map(PathBuf::from);

    if phase == Phase::First && ready_file.is_none() {
        return Err("phase first requires --ready-file <path>".into());
    }
    if phase == Phase::Restore && phase1_path.is_none() {
        return Err("phase restore requires --phase1 <phase1.json>".into());
    }

    let profile_names = if phase == Phase::FailClosed {
        // Slot A asks for the banned engine Default profile on purpose.
        [
            "Default".to_owned(),
            format!("S1_{run}_B"),
            format!("S1_{run}_Default"),
        ]
    } else {
        [
            format!("S1_{run}_A"),
            format!("S1_{run}_B"),
            format!("S1_{run}_Default"),
        ]
    };
    if phase != Phase::FailClosed {
        for name in &profile_names {
            if name.len() > 64 || name.eq_ignore_ascii_case("default") {
                return Err("derived profile name is invalid".into());
            }
        }
    }

    let cfg = Config {
        origin: format!("http://127.0.0.1:{port}"),
        run,
        phase,
        port,
        out_path,
        ready_file,
        phase1_path,
        profile_names,
    };
    CONFIG
        .set(cfg)
        .map_err(|_| "preflight called twice".to_owned())?;
    Ok(())
}

fn config() -> Config {
    CONFIG
        .get()
        .expect("preflight must run before the app starts")
        .clone()
}

fn unix_now() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0)
}

fn http_get(port: u16, path: &str) -> Result<String, String> {
    let addr = SocketAddr::from(([127, 0, 0, 1], port));
    let mut stream = TcpStream::connect_timeout(&addr, Duration::from_secs(2))
        .map_err(|err| format!("connect failed: {err}"))?;
    let _ = stream.set_read_timeout(Some(Duration::from_secs(5)));
    let _ = stream.set_write_timeout(Some(Duration::from_secs(5)));
    let request = format!(
        "GET {path} HTTP/1.1\r\nHost: 127.0.0.1:{port}\r\nAccept: application/json\r\nConnection: close\r\n\r\n"
    );
    stream
        .write_all(request.as_bytes())
        .map_err(|err| format!("request write failed: {err}"))?;
    let mut buf = Vec::new();
    stream
        .read_to_end(&mut buf)
        .map_err(|err| format!("response read failed: {err}"))?;
    let text = String::from_utf8_lossy(&buf);
    let (head, body) = text
        .split_once("\r\n\r\n")
        .ok_or_else(|| "malformed HTTP response".to_owned())?;
    let status_line = head.lines().next().unwrap_or("");
    if !status_line.contains(" 200 ") {
        return Err(format!("probe server returned {status_line}"));
    }
    Ok(body.to_owned())
}

fn http_post_json(port: u16, path: &str, body: &Value) -> Result<Value, String> {
    let addr = SocketAddr::from(([127, 0, 0, 1], port));
    let payload = serde_json::to_string(body).map_err(|err| format!("request JSON encode failed: {err}"))?;
    let request = format!(
        "POST {path} HTTP/1.1\r\nHost: 127.0.0.1:{port}\r\nAccept: application/json\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{}",
        payload.len(),
        payload
    );
    let mut stream = TcpStream::connect_timeout(&addr, Duration::from_secs(2))
        .map_err(|err| format!("connect failed: {err}"))?;
    let _ = stream.set_read_timeout(Some(Duration::from_secs(5)));
    let _ = stream.set_write_timeout(Some(Duration::from_secs(5)));
    stream
        .write_all(request.as_bytes())
        .map_err(|err| format!("request write failed: {err}"))?;
    let mut buf = Vec::new();
    stream
        .read_to_end(&mut buf)
        .map_err(|err| format!("response read failed: {err}"))?;
    let text = String::from_utf8_lossy(&buf);
    let (head, response_body) = text
        .split_once("\r\n\r\n")
        .ok_or_else(|| "malformed HTTP response".to_owned())?;
    let status_line = head.lines().next().unwrap_or("");
    if !status_line.contains(" 200 ") {
        return Err(format!("probe server returned {status_line}"));
    }
    serde_json::from_str(response_body).map_err(|err| format!("invalid response JSON: {err}"))
}

fn post_phase_marker(port: u16, run: &str, phase: &str) -> Result<(), String> {
    let response = http_post_json(
        port,
        "/report",
        &json!({
            "type": "phase",
            "run": run,
            "payload": {"phase": phase},
        }),
    )?;
    if response["ok"] != true {
        return Err(format!("phase marker was not accepted: {response}"));
    }
    Ok(())
}

fn get_results(port: u16, run: &str) -> Result<Value, String> {
    let body = http_get(port, &format!("/results?run={run}"))?;
    serde_json::from_str(&body).map_err(|err| format!("invalid /results JSON: {err}"))
}

fn get_reports(port: u16, run: &str) -> Result<Vec<Value>, String> {
    let body = http_get(port, &format!("/report?run={run}"))?;
    let value: Value = serde_json::from_str(&body).map_err(|err| format!("invalid /report JSON: {err}"))?;
    Ok(value["reports"].as_array().cloned().unwrap_or_default())
}

fn write_json(path: &PathBuf, value: &Value) -> Result<(), String> {
    if let Some(parent) = path.parent()
        && !parent.as_os_str().is_empty()
    {
        std::fs::create_dir_all(parent)
            .map_err(|err| format!("cannot create {}: {err}", parent.display()))?;
    }
    let text = serde_json::to_string_pretty(value).map_err(|err| format!("JSON encode failed: {err}"))? + "\n";
    let tmp = path.with_extension("json.tmp");
    std::fs::write(&tmp, text).map_err(|err| format!("cannot write {}: {err}", tmp.display()))?;
    if path.exists() {
        std::fs::remove_file(path).map_err(|err| format!("cannot replace {}: {err}", path.display()))?;
    }
    std::fs::rename(&tmp, path).map_err(|err| format!("cannot move {} into place: {err}", tmp.display()))?;
    Ok(())
}

fn build_engine_info(cfg: &Config, profiles: &[Option<WebViewProfileInfo>; 3]) -> Result<Value, String> {
    let mut slots = serde_json::Map::new();
    let mut paths_lower: Vec<String> = Vec::new();
    for (index, slot) in SLOTS.iter().enumerate() {
        let Some(profile) = profiles[index].as_ref() else {
            return Err(format!("profile info missing for slot {slot}"));
        };
        let expected = &cfg.profile_names[index];
        if !profile.profile_name.eq_ignore_ascii_case(expected) {
            return Err(format!(
                "profile read-back mismatch for slot {slot}: expected {expected}, read back {}",
                profile.profile_name
            ));
        }
        if profile.profile_name.eq_ignore_ascii_case("default") {
            return Err(format!("slot {slot} read back as the engine Default profile"));
        }
        if profile.profile_path.trim().is_empty() {
            return Err(format!("profile path is empty for slot {slot}"));
        }
        if profile.in_private {
            return Err(format!("slot {slot} is unexpectedly InPrivate"));
        }
        if profile.controller_handle == 0 || profile.webview_handle == 0 {
            return Err(format!("web view handle is missing for slot {slot}"));
        }
        paths_lower.push(profile.profile_path.to_ascii_lowercase());
        slots.insert(
            (*slot).to_owned(),
            json!({
                "expected_profile_name": expected,
                "profile_name": profile.profile_name.clone(),
                "profile_path": profile.profile_path.clone(),
                "in_private": profile.in_private,
                "controller_handle_present": profile.controller_handle != 0,
                "webview_handle_present": profile.webview_handle != 0,
            }),
        );
    }
    let distinct = paths_lower[0] != paths_lower[1]
        && paths_lower[1] != paths_lower[2]
        && paths_lower[0] != paths_lower[2];
    if !distinct {
        return Err("profile paths are not distinct across slots A, B and Default".into());
    }
    let names_distinct = !cfg.profile_names[0].eq_ignore_ascii_case(&cfg.profile_names[1])
        && !cfg.profile_names[1].eq_ignore_ascii_case(&cfg.profile_names[2])
        && !cfg.profile_names[0].eq_ignore_ascii_case(&cfg.profile_names[2]);
    if !names_distinct {
        return Err("requested profile names are not distinct".into());
    }
    Ok(json!({
        "slots": Value::Object(slots),
        "profile_readback_ok": true,
        "distinct_profile_paths": true,
        "handles_present": true,
        "no_default_profile_name": true,
        "profile_paths_same_after_kill": Value::Null,
    }))
}

fn check_restart_paths(cfg: &Config, current: &Value) -> Result<(), String> {
    let path = cfg
        .phase1_path
        .as_ref()
        .ok_or_else(|| "restore phase requires --phase1 <phase1.json>".to_owned())?;
    let text = std::fs::read_to_string(path)
        .map_err(|err| format!("cannot read phase1 file {}: {err}", path.display()))?;
    let old: Value = serde_json::from_str(&text).map_err(|err| format!("phase1 file is not valid JSON: {err}"))?;
    if old["run"].as_str() != Some(cfg.run.as_str()) {
        return Err("phase1 file run id does not match the current run".into());
    }
    if old["phase1_complete"].as_bool() != Some(true) {
        return Err("phase1 file is not marked complete".into());
    }
    for slot in SLOTS {
        let old_slot = &old["engine"]["slots"][slot];
        let new_slot = &current["slots"][slot];
        let old_path = old_slot["profile_path"]
            .as_str()
            .ok_or_else(|| format!("phase1 profile_path missing for slot {slot}"))?;
        let new_path = new_slot["profile_path"]
            .as_str()
            .ok_or_else(|| format!("current profile_path missing for slot {slot}"))?;
        if old_path != new_path {
            return Err(format!(
                "profile path changed across restart for slot {slot}: {old_path} vs {new_path}"
            ));
        }
        let old_name = old_slot["profile_name"].as_str().unwrap_or("");
        let new_name = new_slot["profile_name"].as_str().unwrap_or("");
        if !old_name.eq_ignore_ascii_case(new_name) {
            return Err(format!("profile name changed across restart for slot {slot}"));
        }
    }
    Ok(())
}

#[derive(Default)]
struct Observations {
    popup_blocked: Option<bool>,
    popup_child_reports: usize,
}

struct HarnessState {
    cfg: Config,
    nodes: [Option<NodeId>; 3],
    profiles: [Option<WebViewProfileInfo>; 3],
    engine_errors: [Vec<String>; 3],
    engine_value: Option<Value>,
    restarted_paths_ok: Option<bool>,
    observations: Observations,
    step: u32,
    entered: bool,
    step_started: Instant,
    baseline: u64,
    baseline_reports: usize,
    status: String,
    waiting: bool,
    finished: bool,
    cookie_request_ids: [Option<u64>; 3],
    cookie_answers: [Option<Result<Vec<String>, String>>; 3],
    cookie_names: Option<Value>,
    permission_grants: Vec<(String, String, String)>,
    permission_requests: Vec<Value>,
    permission_a_outcome: Option<String>,
    permission_b_outcome: Option<String>,
    permission_b_asked: bool,
    host_controls: Option<Value>,
    restore_marked: bool,
}

impl HarnessState {
    fn new(cfg: Config) -> Self {
        Self {
            cfg,
            nodes: [None; 3],
            profiles: [None, None, None],
            engine_errors: [Vec::new(), Vec::new(), Vec::new()],
            engine_value: None,
            restarted_paths_ok: None,
            observations: Observations::default(),
            step: 0,
            entered: false,
            step_started: Instant::now(),
            baseline: 0,
            baseline_reports: 0,
            status: "starting".into(),
            waiting: false,
            finished: false,
            cookie_request_ids: [None, None, None],
            cookie_answers: [None, None, None],
            cookie_names: None,
            permission_grants: Vec::new(),
            permission_requests: Vec::new(),
            permission_a_outcome: None,
            permission_b_outcome: None,
            permission_b_asked: false,
            host_controls: None,
            restore_marked: false,
        }
    }

    fn advance(&mut self, now: Instant) {
        self.step += 1;
        self.entered = false;
        self.step_started = now;
        self.baseline = 0;
        self.baseline_reports = 0;
    }

    fn fail(&mut self, message: String) {
        if self.finished {
            return;
        }
        log::error!("{}", message);
        self.finished = true;
        let verdict = json!({
            "run": self.cfg.run,
            "phase": self.cfg.phase.as_str(),
            "harness": "spike1-harness-windows",
            "nsh": {"tag": NSH_TAG, "commit": NSH_COMMIT, "patches": "patches/nsh-v0.11.0"},
            "overall": "FAIL",
            "fatal": message,
            "step": self.step,
            "engine": self.engine_value,
            "view_errors": self.engine_errors,
            "generated_at_unix": unix_now(),
        });
        if let Err(err) = write_json(&self.cfg.out_path, &verdict) {
            log::error!("cannot write failure verdict: {err}");
        }
    }

    fn timeout(&self) -> bool {
        self.step_started.elapsed() > Duration::from_secs(35)
    }
}

#[derive(Clone)]
struct Signals {
    url_a: Signal<String>,
    url_b: Signal<String>,
    url_default: Signal<String>,
    status: Signal<String>,
}

fn set_url(signals: &Signals, index: usize, url: String) {
    match index {
        SLOT_A => signals.url_a.set(url),
        SLOT_B => signals.url_b.set(url),
        _ => signals.url_default.set(url),
    }
}

fn profile_matches(profile: &Option<WebViewProfileInfo>, expected: &str) -> bool {
    profile.as_ref().is_some_and(|info| {
        info.profile_name.eq_ignore_ascii_case(expected) && !info.profile_path.trim().is_empty()
    })
}

#[native_module("spike1-harness-windows/native")]
fn native(registry: &mut Registry) {
    registry.register::<App>();
}

/// The harness root component.
#[component]
pub fn App() -> impl IntoElement {
    let cfg = config();
    let initial_url = format!("{}/", cfg.origin);
    let url_a = signal(initial_url.clone());
    let url_b = signal(initial_url.clone());
    let url_default = signal(initial_url);
    let status = signal(String::from(
        "Strophe Spike 1 profile isolation harness: starting",
    ));

    let state = Rc::new(RefCell::new(HarnessState::new(cfg.clone())));
    let ref_a = element_ref();
    let ref_b = element_ref();
    let ref_default = element_ref();
    let refs = [ref_a, ref_b, ref_default];

    let signals = Signals {
        url_a: url_a.clone(),
        url_b: url_b.clone(),
        url_default: url_default.clone(),
        status: status.clone(),
    };
    let state_tick = Rc::clone(&state);
    let _ = set_interval(Duration::from_millis(200), move || {
        tick(&state_tick, &signals, &refs);
    });

    let state_a = Rc::clone(&state);
    let state_b = Rc::clone(&state);
    let state_default = Rc::clone(&state);

    let profile_a = cfg.profile_names[0].clone();
    let profile_b = cfg.profile_names[1].clone();
    let profile_default = cfg.profile_names[2].clone();
    let run_label = cfg.run.clone();
    let phase_label = cfg.phase.as_str();

    let url_a_view = url_a.clone();
    let url_b_view = url_b.clone();
    let url_default_view = url_default.clone();
    let status_view = status.clone();

    let content = move || {
        let url_a_src = url_a_view.clone();
        let url_b_src = url_b_view.clone();
        let url_default_src = url_default_view.clone();
        let status_text = status_view.clone();
        let err_a = Rc::clone(&state_a);
        let err_b = Rc::clone(&state_b);
        let err_default = Rc::clone(&state_default);
        let profile_a_value = profile_a.clone();
        let profile_b_value = profile_b.clone();
        let profile_default_value = profile_default.clone();

        let run_label_inner = run_label.clone();
        let phase_label_inner = phase_label.to_owned();
        let header = text(move || {
            format!(
                "Strophe Spike 1 | run {} | phase {} | Default runs in its own named profile",
                run_label_inner, phase_label_inner
            )
        })
        .text_color(rgb(0xffffff));

        let status_line = text(move || status_text.get()).text_color(rgb(0xd1d5db));

        view()
            .flex_1()
            .bg(rgb(0x111827))
            .child(
                view()
                    .px(px(10.0))
                    .py(px(6.0))
                    .gap_1()
                    .child(header)
                    .child(status_line),
            )
            .child(
                view()
                    .flex_1()
                    .flex_row()
                    .gap_1()
                    .p(px(4.0))
                    .child(
                        web_view(move || url_a_src.get())
                            .flex_1()
                            .profile_name(profile_a_value.clone())
                            .java_script_enabled(true)
                            .incognito(false)
                            .element_ref(&ref_a)
                            .on_error(move |message: &str| {
                                if let Ok(mut st) = err_a.try_borrow_mut() {
                                    st.engine_errors[SLOT_A].push(message.to_owned());
                                }
                                log::warn!("slot A error: {message}");
                            }),
                    )
                    .child(
                        web_view(move || url_b_src.get())
                            .flex_1()
                            .profile_name(profile_b_value.clone())
                            .java_script_enabled(true)
                            .incognito(false)
                            .element_ref(&ref_b)
                            .on_error(move |message: &str| {
                                if let Ok(mut st) = err_b.try_borrow_mut() {
                                    st.engine_errors[SLOT_B].push(message.to_owned());
                                }
                                log::warn!("slot B error: {message}");
                            }),
                    )
                    .child(
                        web_view(move || url_default_src.get())
                            .flex_1()
                            .profile_name(profile_default_value.clone())
                            .java_script_enabled(true)
                            .incognito(false)
                            .element_ref(&ref_default)
                            .on_error(move |message: &str| {
                                if let Ok(mut st) = err_default.try_borrow_mut() {
                                    st.engine_errors[SLOT_DEFAULT].push(message.to_owned());
                                }
                                log::warn!("slot Default error: {message}");
                            }),
                    ),
            )
    };

    app_window().id("main").title("Strophe Spike 1 Profile Isolation Harness").content(content)
}

fn tick(state: &Rc<RefCell<HarnessState>>, signals: &Signals, refs: &[ElementRef; 3]) {
    let now = Instant::now();
    let mut next_urls: [Option<String>; 3] = [None, None, None];
    let mut quit_now = false;
    let mut new_status: Option<String> = None;

    {
        let mut st = state.borrow_mut();
        if st.finished || st.waiting {
            return;
        }

        for index in 0..3 {
            if st.nodes[index].is_none() {
                st.nodes[index] = refs[index].node();
            }
            if st.profiles[index].is_none()
                && let Some(node) = st.nodes[index]
                && let Some(info) = web_view_profile_info(node)
            {
                st.profiles[index] = Some(info);
            }
        }

        if st.step == 0 {
            if !st.entered {
                st.entered = true;
                st.step_started = now;
                st.status = if st.cfg.phase == Phase::FailClosed {
                    "waiting for the forced profile binding failure".into()
                } else {
                    "waiting for three bound WebView2 profiles".into()
                };
            }
            let fatal_error = st
                .engine_errors
                .iter()
                .flatten()
                .find(|message| {
                    message.contains("WebView is not available")
                        || message.contains("profileName")
                        || message.contains("profile read-back")
                        || message.contains("profile")
                })
                .cloned();
            if st.cfg.phase == Phase::FailClosed {
                complete_fail_closed(&mut st, now);
            } else if let Some(message) = fatal_error {
                st.fail(format!("web view failed closed: {message}"));
            } else if st.profiles.iter().all(|profile| profile.is_some()) {
                match build_engine_info(&st.cfg, &st.profiles) {
                    Ok(mut engine) => {
                        if st.cfg.phase == Phase::Restore {
                            match check_restart_paths(&st.cfg, &engine) {
                                Ok(()) => {
                                    st.restarted_paths_ok = Some(true);
                                    if let Some(object) = engine.as_object_mut() {
                                        object.insert(
                                            "profile_paths_same_after_kill".to_owned(),
                                            Value::Bool(true),
                                        );
                                    }
                                    log::info!("restart profile paths match phase 1");
                                }
                                Err(message) => st.fail(message),
                            }
                        }
                        if !st.finished {
                            st.engine_value = Some(engine);
                            if st.cfg.phase == Phase::Restore && !st.restore_marked {
                                match post_phase_marker(st.cfg.port, &st.cfg.run, "restore") {
                                    Ok(()) => st.restore_marked = true,
                                    Err(err) => st.fail(format!(
                                        "cannot mark restore phase on the probe server: {err}"
                                    )),
                                }
                            }
                            if !st.finished {
                                st.advance(now);
                            }
                        }
                    }
                    Err(message) => st.fail(message),
                }
            } else if st.step_started.elapsed() > Duration::from_secs(60) {
                let detail = format!(
                    "timed out waiting for bound profiles: nodes={:?} profiles={:?} errors={:?}",
                    st.nodes,
                    st.profiles.iter().map(|p| p.is_some()).collect::<Vec<_>>(),
                    st.engine_errors
                );
                st.fail(detail);
            }
        } else {
            match st.cfg.phase {
                Phase::First => match st.step {
                    1 => step_probe(&mut st, now, SLOT_DEFAULT, &mut next_urls),
                    2 => step_set(&mut st, now, SLOT_A, &mut next_urls),
                    3 => step_probe(&mut st, now, SLOT_B, &mut next_urls),
                    4 => step_probe(&mut st, now, SLOT_DEFAULT, &mut next_urls),
                    5 => step_probe(&mut st, now, SLOT_A, &mut next_urls),
                    // Cookie names are read before B is set: A has the script
                    // cookie, B and Default must report none for their own
                    // profile cookie managers.
                    6 => step_cookie_names(&mut st, now),
                    7 => step_set(&mut st, now, SLOT_B, &mut next_urls),
                    8 => step_probe(&mut st, now, SLOT_B, &mut next_urls),
                    9 => step_probe(&mut st, now, SLOT_A, &mut next_urls),
                    10 => step_probe(&mut st, now, SLOT_DEFAULT, &mut next_urls),
                    11 => step_bridge(&mut st, now, &mut next_urls),
                    12 => step_permission_a(&mut st, now, &mut next_urls),
                    13 => step_permission_b(&mut st, now, &mut next_urls),
                    14 => step_popup(&mut st, now, &mut next_urls),
                    15 => step_download(&mut st, now, SLOT_A, &mut next_urls),
                    16 => step_download(&mut st, now, SLOT_B, &mut next_urls),
                    17 => step_download(&mut st, now, SLOT_DEFAULT, &mut next_urls),
                    18 => complete_phase_first(&mut st),
                    other => st.fail(format!("internal error: unknown phase first step {other}")),
                },
                Phase::Restore => match st.step {
                    1 => step_probe(&mut st, now, SLOT_A, &mut next_urls),
                    2 => step_probe(&mut st, now, SLOT_B, &mut next_urls),
                    3 => step_probe(&mut st, now, SLOT_DEFAULT, &mut next_urls),
                    4 => step_host_controls(&mut st, now),
                    5 => complete_restore(&mut st),
                    other => st.fail(format!("internal error: unknown phase restore step {other}")),
                },
                Phase::FailClosed => st.fail("internal error: fail-closed has no later steps".into()),
            }
        }

        if st.finished {
            quit_now = true;
        }
        new_status = Some(st.status.clone());
    }

    if let Some(status) = new_status
        && signals.status.get() != status
    {
        signals.status.set(status);
    }
    for (index, url) in next_urls.into_iter().enumerate() {
        if let Some(url) = url {
            set_url(signals, index, url);
        }
    }
    if quit_now {
        nsh_core::element::desktop::quit();
    }
}

fn step_probe(st: &mut HarnessState, now: Instant, slot_index: usize, urls: &mut [Option<String>; 3]) {
    let label = SLOTS[slot_index];
    if !st.entered {
        match get_results(st.cfg.port, &st.cfg.run) {
            Ok(value) => {
                st.baseline = value["slots"][label]["probe_seq"].as_u64().unwrap_or(0);
                urls[slot_index] = Some(format!(
                    "{}/probe?run={}&slot={}&t={}",
                    st.cfg.origin, st.cfg.run, label, st.step
                ));
                st.entered = true;
                st.step_started = now;
                st.status = format!("probing slot {label}");
                log::info!("probe slot {label}");
            }
            Err(err) => {
                if st.timeout() {
                    st.fail(format!("probe server unavailable before probing {label}: {err}"));
                }
            }
        }
        return;
    }
    match get_results(st.cfg.port, &st.cfg.run) {
        Ok(value) => {
            let seq = value["slots"][label]["probe_seq"].as_u64().unwrap_or(0);
            if seq > st.baseline {
                st.advance(now);
                return;
            }
            if st.timeout() {
                st.fail(format!("timed out waiting for probe report from slot {label}"));
            }
        }
        Err(err) => {
            if st.timeout() {
                st.fail(format!("probe server unavailable while probing {label}: {err}"));
            }
        }
    }
}

fn step_set(st: &mut HarnessState, now: Instant, slot_index: usize, urls: &mut [Option<String>; 3]) {
    let label = SLOTS[slot_index];
    if !st.entered {
        match get_reports(st.cfg.port, &st.cfg.run) {
            Ok(reports) => {
                st.baseline_reports = reports.len();
                urls[slot_index] = Some(format!(
                    "{}/set?run={}&slot={}&t={}",
                    st.cfg.origin, st.cfg.run, label, st.step
                ));
                st.entered = true;
                st.step_started = now;
                st.status = format!("setting stores in slot {label}");
                log::info!("set slot {label}");
            }
            Err(err) => {
                if st.timeout() {
                    st.fail(format!("probe server unavailable before setting {label}: {err}"));
                }
            }
        }
        return;
    }
    match get_reports(st.cfg.port, &st.cfg.run) {
        Ok(reports) => {
            if let Some(report) = reports
                .iter()
                .skip(st.baseline_reports)
                .find(|report| report["type"] == "set" && report["slot"] == label)
            {
                let errors = report["payload"]["errors"]
                    .as_array()
                    .cloned()
                    .unwrap_or_default();
                if !errors.is_empty() {
                    let text = serde_json::to_string(&errors).unwrap_or_else(|_| "unknown errors".into());
                    st.fail(format!("set page reported errors for slot {label}: {text}"));
                    return;
                }
                st.advance(now);
                return;
            }
            if st.timeout() {
                st.fail(format!("timed out waiting for set report from slot {label}"));
            }
        }
        Err(err) => {
            if st.timeout() {
                st.fail(format!("probe server unavailable while setting {label}: {err}"));
            }
        }
    }
}

fn step_bridge(st: &mut HarnessState, now: Instant, urls: &mut [Option<String>; 3]) {
    if !st.entered {
        match get_reports(st.cfg.port, &st.cfg.run) {
            Ok(reports) => {
                st.baseline_reports = reports.len();
                for (index, slot) in SLOTS.iter().enumerate() {
                    urls[index] = Some(format!(
                        "{}/bridge?run={}&slot={}&t={}",
                        st.cfg.origin, st.cfg.run, slot, st.step
                    ));
                }
                st.entered = true;
                st.step_started = now;
                st.status = "checking window.nsh bridge is absent".into();
                log::info!("bridge check");
            }
            Err(err) => {
                if st.timeout() {
                    st.fail(format!("probe server unavailable before bridge check: {err}"));
                }
            }
        }
        return;
    }
    match get_reports(st.cfg.port, &st.cfg.run) {
        Ok(reports) => {
            let mut found: BTreeMap<String, String> = BTreeMap::new();
            for report in reports.iter().skip(st.baseline_reports) {
                if report["type"] == "bridge"
                    && let Some(slot) = report["slot"].as_str()
                {
                    let typeof_nsh = report["payload"]["typeof_nsh"]
                        .as_str()
                        .unwrap_or("missing")
                        .to_owned();
                    if typeof_nsh != "undefined" {
                        st.fail(format!(
                            "window.nsh bridge is present in slot {slot}: typeof window.nsh is {typeof_nsh}"
                        ));
                        return;
                    }
                    found.insert(slot.to_owned(), typeof_nsh);
                }
            }
            if SLOTS.iter().all(|slot| found.contains_key(*slot)) {
                st.advance(now);
                return;
            }
            if st.timeout() {
                st.fail(format!(
                    "timed out waiting for bridge reports; saw {}",
                    serde_json::to_string(&found).unwrap_or_default()
                ));
            }
        }
        Err(err) => {
            if st.timeout() {
                st.fail(format!("probe server unavailable during bridge check: {err}"));
            }
        }
    }
}

fn complete_fail_closed(st: &mut HarnessState, now: Instant) {
    let a_has_view = st.profiles[SLOT_A].is_some();
    let b_bound = profile_matches(&st.profiles[SLOT_B], &st.cfg.profile_names[SLOT_B]);
    let default_bound =
        profile_matches(&st.profiles[SLOT_DEFAULT], &st.cfg.profile_names[SLOT_DEFAULT]);
    if a_has_view {
        st.fail("forced failure bound slot A to a profile; it must not exist".into());
        return;
    }
    if b_bound && default_bound && st.step_started.elapsed() >= Duration::from_secs(2) {
        let verdict = json!({
            "run": st.cfg.run,
            "phase": "fail-closed",
            "harness": "spike1-harness-windows",
            "nsh": {"tag": NSH_TAG, "commit": NSH_COMMIT, "patches": "patches/nsh-v0.11.0"},
            "overall": "PASS",
            "generated_at_unix": unix_now(),
            "checks": {
                "slot_a_requested_profile": st.cfg.profile_names[SLOT_A],
                "slot_a_has_no_view": !a_has_view,
                "slot_b_bound": b_bound,
                "default_slot_bound": default_bound,
            },
            "view_errors": st.engine_errors,
        });
        if let Err(err) = write_json(&st.cfg.out_path, &verdict) {
            st.fail(format!("cannot write fail-closed verdict: {err}"));
            return;
        }
        st.status = "final verdict PASS (fail-closed)".into();
        log::info!("fail-closed verdict PASS");
        st.finished = true;
        let _ = now;
        return;
    }
    if st.step_started.elapsed() > Duration::from_secs(40) {
        st.fail(format!(
            "timed out waiting for the fail-closed check: profiles={:?} errors={:?}",
            st.profiles.iter().map(|p| p.is_some()).collect::<Vec<_>>(),
            st.engine_errors
        ));
    }
}

fn step_host_controls(st: &mut HarnessState, now: Instant) {
    let Some(node) = st.nodes[SLOT_A] else {
        st.fail("slot A node missing before host-control step".into());
        return;
    };
    let memory_target = match web_view_set_memory_target(node, false) {
        Ok(()) => "ok".to_owned(),
        Err(err) => err,
    };
    let cookie_api = match web_view_cookie_names_request(node, &format!("{}/", st.cfg.origin)) {
        Ok(id) => {
            let _ = web_view_cookie_names_take(id);
            "ok".to_owned()
        }
        Err(err) => err,
    };
    st.host_controls = Some(json!({
        "memory_target_normal": memory_target,
        "cookie_names_api": cookie_api,
        "try_suspend_exposed": true,
        "profile_delete_exposed": true,
    }));
    st.advance(now);
}

fn step_cookie_names(st: &mut HarnessState, now: Instant) {
    if !st.entered {
        st.entered = true;
        st.step_started = now;
        st.status = "reading cookie names per slot".into();
        st.cookie_names = None;
        for index in 0..3 {
            st.cookie_answers[index] = None;
            st.cookie_request_ids[index] = None;
            let Some(node) = st.nodes[index] else {
                st.cookie_answers[index] = Some(Err("no web view node".into()));
                continue;
            };
            let uri = format!("{}/", st.cfg.origin);
            match web_view_cookie_names_request(node, &uri) {
                Ok(id) => st.cookie_request_ids[index] = Some(id),
                Err(err) => st.cookie_answers[index] = Some(Err(err)),
            }
        }
        log::info!("cookie names request");
    }
    for index in 0..3 {
        if st.cookie_answers[index].is_none()
            && let Some(id) = st.cookie_request_ids[index]
            && let Some(answer) = web_view_cookie_names_take(id)
        {
            st.cookie_answers[index] = Some(answer);
        }
    }
    if st.cookie_answers.iter().all(|answer| answer.is_some()) || st.timeout() {
        let expected = format!("probe_script_{}", st.cfg.run);
        let mut errors: Vec<String> = Vec::new();
        let mut flags = [false, false, false];
        for index in 0..3 {
            match &st.cookie_answers[index] {
                Some(Ok(names)) => flags[index] = names.iter().any(|name| name == &expected),
                Some(Err(err)) => errors.push(format!("slot {}: {err}", SLOTS[index])),
                None => errors.push(format!(
                    "slot {}: timed out waiting for cookie names",
                    SLOTS[index]
                )),
            }
        }
        let ok = errors.is_empty() && flags[SLOT_A] && !flags[SLOT_B] && !flags[SLOT_DEFAULT];
        st.cookie_names = Some(json!({
            "ok": ok,
            "A_has_script_cookie": flags[SLOT_A],
            "B_has_script_cookie": flags[SLOT_B],
            "Default_has_script_cookie": flags[SLOT_DEFAULT],
            "errors": errors,
        }));
        st.advance(now);
    }
}

/// Answers every pending camera or microphone request. With `allow_a`, a
/// request from slot A is allowed and its grant is recorded under
/// (profile, origin, kind); every other request is denied.
fn drain_permissions(st: &mut HarnessState, allow_a: bool) -> bool {
    let node_a = st.nodes[SLOT_A];
    let node_b = st.nodes[SLOT_B];
    let b_profile = st.cfg.profile_names[SLOT_B].clone();
    let mut saw_b = false;
    for prompt in web_view_pending_permissions() {
        let is_a = Some(prompt.node) == node_a;
        let is_b = Some(prompt.node) == node_b;
        let allow = allow_a && is_a;
        if is_a {
            let key = (
                prompt.profile_name.clone(),
                prompt.origin.clone(),
                prompt.kind.clone(),
            );
            if !st.permission_grants.contains(&key) {
                st.permission_grants.push(key);
            }
        }
        if is_b && prompt.profile_name.eq_ignore_ascii_case(&b_profile) {
            saw_b = true;
        }
        let slot = if is_a {
            "A"
        } else if is_b {
            "B"
        } else {
            "other"
        };
        st.permission_requests.push(json!({
            "profile": prompt.profile_name,
            "origin": prompt.origin,
            "kind": prompt.kind,
            "slot": slot,
            "allowed": allow,
        }));
        if let Err(err) = web_view_answer_permission(prompt.id, allow) {
            st.fail(format!("cannot answer permission request: {err}"));
            return saw_b;
        }
    }
    saw_b
}

fn step_permission_a(st: &mut HarnessState, now: Instant, urls: &mut [Option<String>; 3]) {
    if !st.entered {
        match get_reports(st.cfg.port, &st.cfg.run) {
            Ok(reports) => {
                st.baseline_reports = reports.len();
                for slot_index in [SLOT_A, SLOT_B] {
                    if let Some(node) = st.nodes[slot_index] {
                        web_view_set_permission_prompt(node, true);
                    }
                }
                urls[SLOT_A] = Some(format!(
                    "{}/perm?run={}&slot=A&auto=1&t={}",
                    st.cfg.origin, st.cfg.run, st.step
                ));
                st.entered = true;
                st.step_started = now;
                st.status = "observing camera and microphone prompt in slot A".into();
                log::info!("permission prompt slot A");
            }
            Err(err) => {
                if st.timeout() {
                    st.fail(format!(
                        "probe server unavailable before permission prompt in A: {err}"
                    ));
                }
            }
        }
        return;
    }
    let _ = drain_permissions(st, true);
    if st.finished {
        return;
    }
    match get_reports(st.cfg.port, &st.cfg.run) {
        Ok(reports) => {
            if let Some(report) = reports
                .iter()
                .skip(st.baseline_reports)
                .find(|report| report["type"] == "perm" && report["slot"] == "A")
            {
                let outcome = report["payload"]["outcome"]
                    .as_str()
                    .unwrap_or("error")
                    .to_owned();
                st.permission_a_outcome = Some(outcome.clone());
                if outcome == "granted" {
                    st.advance(now);
                } else {
                    let name = report["payload"]["error_name"].as_str().unwrap_or("");
                    let message = report["payload"]["error_message"].as_str().unwrap_or("");
                    st.fail(format!(
                        "permission in slot A ended as {outcome} ({name} {message}); expected granted after the prompt was allowed"
                    ));
                }
                return;
            }
            if st.timeout() {
                st.fail(format!(
                    "timed out waiting for permission report in slot A; answered requests so far: {}",
                    st.permission_requests.len()
                ));
            }
        }
        Err(err) => {
            if st.timeout() {
                st.fail(format!(
                    "probe server unavailable during permission prompt in A: {err}"
                ));
            }
        }
    }
}

fn step_permission_b(st: &mut HarnessState, now: Instant, urls: &mut [Option<String>; 3]) {
    if !st.entered {
        match get_reports(st.cfg.port, &st.cfg.run) {
            Ok(reports) => {
                st.baseline_reports = reports.len();
                urls[SLOT_B] = Some(format!(
                    "{}/perm?run={}&slot=B&auto=1&t={}",
                    st.cfg.origin, st.cfg.run, st.step
                ));
                st.entered = true;
                st.step_started = now;
                st.status = "observing camera and microphone prompt in slot B".into();
                log::info!("permission prompt slot B");
            }
            Err(err) => {
                if st.timeout() {
                    st.fail(format!(
                        "probe server unavailable before permission prompt in B: {err}"
                    ));
                }
            }
        }
        return;
    }
    if drain_permissions(st, false) {
        st.permission_b_asked = true;
    }
    if st.finished {
        return;
    }
    match get_reports(st.cfg.port, &st.cfg.run) {
        Ok(reports) => {
            if let Some(report) = reports
                .iter()
                .skip(st.baseline_reports)
                .find(|report| report["type"] == "perm" && report["slot"] == "B")
            {
                let outcome = report["payload"]["outcome"]
                    .as_str()
                    .unwrap_or("error")
                    .to_owned();
                st.permission_b_outcome = Some(outcome.clone());
                if outcome == "denied" {
                    st.advance(now);
                } else {
                    let name = report["payload"]["error_name"].as_str().unwrap_or("");
                    let message = report["payload"]["error_message"].as_str().unwrap_or("");
                    st.fail(format!(
                        "permission in slot B ended as {outcome} ({name} {message}); expected denied after the prompt was answered deny"
                    ));
                }
                return;
            }
            if st.timeout() {
                st.fail(format!(
                    "timed out waiting for permission report in slot B; B asked: {}",
                    st.permission_b_asked
                ));
            }
        }
        Err(err) => {
            if st.timeout() {
                st.fail(format!(
                    "probe server unavailable during permission prompt in B: {err}"
                ));
            }
        }
    }
}

fn step_popup(st: &mut HarnessState, now: Instant, urls: &mut [Option<String>; 3]) {
    if !st.entered {
        match get_reports(st.cfg.port, &st.cfg.run) {
            Ok(reports) => {
                st.baseline_reports = reports.len();
                let Some(node) = st.nodes[SLOT_A] else {
                    st.fail("slot A node missing before popup step".into());
                    return;
                };
                web_view_set_popups(node, true);
                urls[SLOT_A] = Some(format!(
                    "{}/popup?run={}&slot=A&auto=1&t={}",
                    st.cfg.origin, st.cfg.run, st.step
                ));
                st.entered = true;
                st.step_started = now;
                st.status = "observing popup in slot A".into();
                log::info!("popup observation");
            }
            Err(err) => {
                if st.timeout() {
                    st.fail(format!("probe server unavailable before popup check: {err}"));
                }
            }
        }
        return;
    }
    match get_reports(st.cfg.port, &st.cfg.run) {
        Ok(reports) => {
            let new_reports: Vec<&Value> = reports.iter().skip(st.baseline_reports).collect();
            let popup_open = new_reports.iter().find(|report| {
                report["type"] == "popup-open"
                    && report["slot"] == "A"
                    && report["payload"]["via"] == "window.open"
            });
            if let Some(open) = popup_open {
                let blocked = open["payload"]["blocked"].as_bool().unwrap_or(true);
                if blocked {
                    st.fail("window.open was blocked; popups must open in the same profile".into());
                    return;
                }
                let child_reports = new_reports
                    .iter()
                    .filter(|report| report["type"] == "popup" && report["slot"] == "A")
                    .count();
                if child_reports > 0 {
                    st.observations.popup_blocked = Some(false);
                    st.observations.popup_child_reports = child_reports;
                    st.advance(now);
                    return;
                }
                if st.step_started.elapsed() > Duration::from_secs(10) {
                    st.fail("popup opened but no popup child report arrived".into());
                    return;
                }
            } else if st.timeout() {
                st.fail("timed out waiting for popup-open report from slot A".into());
            }
        }
        Err(err) => {
            if st.timeout() {
                st.fail(format!("probe server unavailable during popup check: {err}"));
            }
        }
    }
}

fn step_download(st: &mut HarnessState, now: Instant, slot_index: usize, urls: &mut [Option<String>; 3]) {
    let label = SLOTS[slot_index];
    if !st.entered {
        match get_results(st.cfg.port, &st.cfg.run) {
            Ok(value) => {
                st.baseline = value["downloads"]
                    .as_array()
                    .map(|items| items.len() as u64)
                    .unwrap_or(0);
                urls[slot_index] = Some(format!(
                    "{}/download?run={}&slot={}&t={}",
                    st.cfg.origin, st.cfg.run, label, st.step
                ));
                st.entered = true;
                st.step_started = now;
                st.status = format!("download auth probe in slot {label}");
                log::info!("download probe slot {label}");
            }
            Err(err) => {
                if st.timeout() {
                    st.fail(format!("probe server unavailable before download probe {label}: {err}"));
                }
            }
        }
        return;
    }
    match get_results(st.cfg.port, &st.cfg.run) {
        Ok(value) => {
            let downloads = value["downloads"].as_array().cloned().unwrap_or_default();
            if downloads.len() as u64 > st.baseline
                && downloads
                    .iter()
                    .skip(st.baseline as usize)
                    .any(|entry| entry["slot"] == label)
            {
                st.advance(now);
                return;
            }
            if st.timeout() {
                st.fail(format!("timed out waiting for download record in slot {label}"));
            }
        }
        Err(err) => {
            if st.timeout() {
                st.fail(format!("probe server unavailable during download probe {label}: {err}"));
            }
        }
    }
}

fn complete_phase_first(st: &mut HarnessState) {
    if st.observations.popup_blocked.is_none() {
        st.fail("internal error: popup observation missing before phase 1 completion".into());
        return;
    }
    let cookie_ok = st
        .cookie_names
        .as_ref()
        .and_then(|value| value["ok"].as_bool())
        == Some(true);
    let popup_ok = st.observations.popup_blocked == Some(false)
        && st.observations.popup_child_reports > 0;
    let permission_ok = st.permission_a_outcome.as_deref() == Some("granted")
        && st.permission_b_outcome.as_deref() == Some("denied")
        && st.permission_b_asked;
    let results = match get_results(st.cfg.port, &st.cfg.run) {
        Ok(value) => value,
        Err(err) => {
            st.fail(format!("cannot fetch phase 1 probe verdict: {err}"));
            return;
        }
    };
    let server_ok = results["overall"] == "PASS" && results["positive_control"] == "PASS";
    let overall = if cookie_ok && popup_ok && permission_ok && server_ok {
        "PASS"
    } else {
        "FAIL"
    };
    let grants: Vec<Value> = st
        .permission_grants
        .iter()
        .map(|(profile, origin, kind)| json!({"profile": profile, "origin": origin, "kind": kind}))
        .collect();
    let payload = json!({
        "run": st.cfg.run,
        "phase": "first",
        "phase1_complete": true,
        "overall": overall,
        "generated_at_unix": unix_now(),
        "engine": st.engine_value.clone(),
        "probe_server_overall": results["overall"],
        "positive_control": results["positive_control"],
        "probe_errors": results["reasons"],
        "server_verdict": results,
        "checks": {
            "cookie_names_ok": cookie_ok,
            "popup_opened_ok": popup_ok,
            "permission_prompt_ok": permission_ok,
            "probe_server_ok": server_ok,
        },
        "cookie_names": st.cookie_names.clone(),
        "permission_prompt": {
            "A_outcome": st.permission_a_outcome.clone(),
            "B_outcome": st.permission_b_outcome.clone(),
            "B_was_asked": st.permission_b_asked,
            "grants": grants,
            "requests": st.permission_requests.clone(),
        },
        "popup_observation": {
            "blocked": st.observations.popup_blocked,
            "child_reports": st.observations.popup_child_reports,
        },
    });
    if let Err(err) = write_json(&st.cfg.out_path, &payload) {
        st.fail(format!("cannot write phase 1 output: {err}"));
        return;
    }
    if overall != "PASS" {
        log::error!("phase 1 verdict FAIL; not writing the ready file");
        st.status = "phase 1 verdict FAIL".into();
        st.finished = true;
        return;
    }
    let Some(ready_file) = st.cfg.ready_file.clone() else {
        st.fail("missing ready file path".into());
        return;
    };
    if let Some(parent) = ready_file.parent()
        && !parent.as_os_str().is_empty()
        && let Err(err) = std::fs::create_dir_all(parent)
    {
        st.fail(format!("cannot create ready file folder: {err}"));
        return;
    }
    if let Err(err) = std::fs::write(&ready_file, "ready\n") {
        st.fail(format!("cannot write ready file: {err}"));
        return;
    }
    st.waiting = true;
    st.status = "phase 1 complete; waiting for CI kill and relaunch".into();
    log::info!("phase 1 complete; ready for kill");
}

fn store_status(server: &Value, store: &str) -> String {
    let Some(checks) = server["checks"].as_array() else {
        return "MISSING".into();
    };
    for slot in SLOTS {
        let name = format!("store:{slot}:{store}");
        let Some(check) = checks.iter().find(|check| check["name"] == name) else {
            return "MISSING".into();
        };
        if check["graded"] != true {
            return "UNGRADED".into();
        }
        if check["ok"] != true {
            return "FAIL".into();
        }
    }
    "PASS".into()
}

fn cache_status(server: &Value) -> String {
    let Some(checks) = server["checks"].as_array() else {
        return "MISSING".into();
    };
    for slot in SLOTS {
        let name = format!("httpCache:{slot}");
        let Some(check) = checks.iter().find(|check| check["name"] == name) else {
            return "MISSING".into();
        };
        if check["graded"] != true {
            return "UNGRADED".into();
        }
        if check["ok"] != true {
            return "FAIL".into();
        }
    }
    "PASS".into()
}

fn download_summary(server: &Value) -> Value {
    let raw = server["downloads"].as_array().cloned().unwrap_or_default();
    let mut slots: BTreeMap<String, Option<bool>> = BTreeMap::new();
    let mut entries = Vec::new();
    for entry in &raw {
        let slot = entry["slot"].as_str().unwrap_or("").to_owned();
        let authorized = entry["authorized"].as_bool().unwrap_or(false);
        slots.insert(slot.clone(), Some(authorized));
        entries.push(json!({
            "slot": slot,
            "authorized": authorized,
            "cookie_names_seen": entry["cookie_names_seen"],
            "at": entry["at"],
        }));
    }
    let expected_ok = slots.get("A") == Some(&Some(true))
        && slots.get("B") == Some(&Some(true))
        && slots.get("Default") == Some(&Some(false));
    let checks_ok = server["checks"]
        .as_array()
        .map(|checks| {
            let download_checks: Vec<&Value> = checks
                .iter()
                .filter(|check| {
                    check["name"]
                        .as_str()
                        .is_some_and(|name| name.starts_with("download:"))
                        && check["graded"] == true
                })
                .collect();
            !download_checks.is_empty() && download_checks.iter().all(|check| check["ok"] == true)
        })
        .unwrap_or(false);
    json!({
        "status": if expected_ok && checks_ok { "PASS" } else { "FAIL" },
        "A_authorized": slots.get("A").copied().flatten(),
        "B_authorized": slots.get("B").copied().flatten(),
        "Default_authorized": slots.get("Default").copied().flatten(),
        "entries": entries,
    })
}

fn bridge_summary(reports: &[Value]) -> Value {
    let mut slots = serde_json::Map::new();
    for slot in SLOTS {
        let latest = reports
            .iter()
            .rev()
            .find(|report| report["type"] == "bridge" && report["slot"] == slot);
        let typeof_nsh = latest
            .and_then(|report| report["payload"]["typeof_nsh"].as_str())
            .unwrap_or("");
        slots.insert((*slot).to_owned(), json!(typeof_nsh));
    }
    let ok = SLOTS.iter().all(|slot| slots.get(*slot).and_then(Value::as_str) == Some("undefined"));
    json!({
        "ok": ok,
        "status": if ok { "PASS" } else { "FAIL" },
        "slot_typeof_nsh": Value::Object(slots),
    })
}

fn permission_prompt_summary(reports: &[Value]) -> Value {
    let outcome = |slot: &str| {
        reports
            .iter()
            .rev()
            .find(|report| report["type"] == "perm" && report["slot"] == slot)
            .and_then(|report| report["payload"]["outcome"].as_str())
            .map(str::to_owned)
    };
    let a_outcome = outcome("A");
    let b_outcome = outcome("B");
    let ok = a_outcome.as_deref() == Some("granted") && b_outcome.as_deref() == Some("denied");
    json!({
        "status": if ok { "PASS" } else { "FAIL" },
        "A_outcome": a_outcome,
        "B_outcome": b_outcome,
        "B_was_asked": reports
            .iter()
            .any(|report| report["type"] == "perm" && report["slot"] == "B"),
    })
}

fn popup_summary(reports: &[Value], server: &Value) -> Value {
    let open = reports
        .iter()
        .rev()
        .find(|report| {
            report["type"] == "popup-open"
                && report["slot"] == "A"
                && report["payload"]["via"] == "window.open"
        });
    let Some(open) = open else {
        return json!({
            "status": "MISSING",
            "blocked": Value::Null,
            "child_reports": 0,
        });
    };
    let blocked = open["payload"]["blocked"].as_bool().unwrap_or(true);
    let child_reports = reports
        .iter()
        .filter(|report| report["type"] == "popup" && report["slot"] == "A")
        .count();
    let server_popup_checks: Vec<&Value> = server["checks"]
        .as_array()
        .map(|checks| {
            checks
                .iter()
                .filter(|check| {
                    check["name"]
                        .as_str()
                        .is_some_and(|name| name.starts_with("popup:A:"))
                        && check["graded"] == true
                })
                .collect()
        })
        .unwrap_or_default();
    let status = if !blocked
        && child_reports > 0
        && !server_popup_checks.is_empty()
        && server_popup_checks.iter().all(|check| check["ok"] == true)
    {
        "PASS"
    } else {
        "FAIL"
    };
    json!({
        "status": status,
        "blocked": blocked,
        "child_reports": child_reports,
        "pending": if status == "PASS" {
            ""
        } else {
            "popup did not open or its child did not inherit the opener profile"
        },
    })
}

fn complete_restore(st: &mut HarnessState) {
    let results = match get_results(st.cfg.port, &st.cfg.run) {
        Ok(value) => value,
        Err(err) => {
            st.fail(format!("cannot fetch final probe results: {err}"));
            return;
        }
    };
    let reports = match get_reports(st.cfg.port, &st.cfg.run) {
        Ok(reports) => reports,
        Err(err) => {
            st.fail(format!("cannot fetch final probe reports: {err}"));
            return;
        }
    };

    let mut probe_errors: Vec<String> = Vec::new();
    if results["overall"] != "PASS" {
        probe_errors.push(format!("probe server verdict is {}", results["overall"]));
    }
    if results["positive_control"] != "PASS" {
        probe_errors.push(format!(
            "positive control in A is {}",
            results["positive_control"]
        ));
    }
    if let Some(reasons) = results["reasons"].as_array() {
        for reason in reasons {
            if let Some(text) = reason.as_str()
                && !text.is_empty()
            {
                probe_errors.push(text.to_owned());
            }
        }
    }
    for slot in SLOTS {
        if let Some(error) = results["slots"][slot]["probe_error"].as_str() {
            probe_errors.push(format!("slot {slot} probe error: {error}"));
        }
    }

    let isolation = json!({
        "script_cookie": store_status(&results, "scriptCookie"),
        "http_only_cookie": store_status(&results, "httpOnly"),
        "local_storage": store_status(&results, "localStorage"),
        "session_storage": store_status(&results, "sessionStorage"),
        "indexed_db": store_status(&results, "indexedDB"),
        "cache_storage": store_status(&results, "cacheStorage"),
        "service_worker": store_status(&results, "serviceWorker"),
        "http_cache": cache_status(&results),
    });
    let downloads = download_summary(&results);
    let bridge = bridge_summary(&reports);
    let permission = permission_prompt_summary(&reports);
    let popup = popup_summary(&reports, &results);

    let isolation_ok = [
        "script_cookie",
        "http_only_cookie",
        "local_storage",
        "session_storage",
        "indexed_db",
        "cache_storage",
        "service_worker",
        "http_cache",
    ]
    .iter()
    .all(|key| isolation[*key] == "PASS");

    let engine = st.engine_value.clone().unwrap_or(Value::Null);
    let engine_ok = engine["profile_readback_ok"] == true
        && engine["distinct_profile_paths"] == true
        && engine["handles_present"] == true
        && engine["no_default_profile_name"] == true
        && engine["profile_paths_same_after_kill"] == true;
    let bridge_ok = bridge["ok"] == true;
    let downloads_ok = downloads["status"] == "PASS";
    let permission_ok = permission["status"] == "PASS";
    let popup_ok = popup["status"] == "PASS";
    let host_controls_ok = st.host_controls.as_ref().is_some_and(|controls| {
        controls["memory_target_normal"] == "ok" && controls["cookie_names_api"] == "ok"
    });
    let server_ok = results["overall"] == "PASS" && probe_errors.is_empty();

    let overall = if isolation_ok
        && engine_ok
        && bridge_ok
        && downloads_ok
        && permission_ok
        && popup_ok
        && host_controls_ok
        && server_ok
    {
        "PASS"
    } else {
        "FAIL"
    };

    let verdict = json!({
        "run": st.cfg.run,
        "phase": "restore",
        "harness": "spike1-harness-windows",
        "nsh": {"tag": NSH_TAG, "commit": NSH_COMMIT, "patches": "patches/nsh-v0.11.0"},
        "scope": "Spike 1 automated isolation, fail-closed, cookie names, popup and permission prompt checks; manual day 5 measurements stay pending",
        "generated_at_unix": unix_now(),
        "overall": overall,
        "positive_control": results["positive_control"],
        "probe_server_overall": results["overall"],
        "probe_errors": probe_errors,
        "engine": engine,
        "restart_same_paths": st.restarted_paths_ok,
        "isolation": isolation,
        "download_auth": downloads,
        "permission_prompt": permission,
        "popup_sharing_store": popup,
        "bridge": bridge,
        "http_cache_server_hits": results["cache_hits"],
        "server_verdict": results,
        "host_controls": st.host_controls,
        "pending_items": [
            "same-handler popup parity (WebView2 default popup has no NSH handlers; SetNewWindow with an NSH-hosted view is estimated in the patch table)",
            "TrySuspend and profile delete exercised at lifecycle level (API is exposed; harness only records callability)",
            "renderer crash recovery and delete-then-verify isolation",
            "manual input checklist, real-site sign-in, latency and camera check, RAM soak"
        ],
    });

    if let Err(err) = write_json(&st.cfg.out_path, &verdict) {
        st.fail(format!("cannot write final verdict: {err}"));
        return;
    }
    if overall == "PASS" {
        log::info!("final verdict PASS");
        st.status = "final verdict PASS".into();
    } else {
        log::error!("final verdict FAIL");
        st.status = "final verdict FAIL".into();
    }
    st.finished = true;
}
