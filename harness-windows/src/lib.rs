//! Spike 0 Windows bare harness on NSH v0.11.0.
//!
//! One NSH `WebView`, default user agent (no `user_agent` prop is set),
//! JavaScript and DOM storage on, not incognito, no page scripts injected.
//! Site-N origins are loaded from a local config file at runtime; CI never
//! reads `spike.local.json`.
//!
//! Stock NSH v0.11.0 always blocks `NewWindowRequested`
//! (`crates/nsh-platform-windows/src/native/web.rs` calls `SetHandled(true)`),
//! so the `second-view` popup mode flag is recorded and shown, but automatic
//! popup handoff is a known blocker documented in
//! `docs/spike0-harness-notes.md`.

use std::path::PathBuf;
use std::rc::Rc;

use nsh_core::element::desktop::window as app_window;
use nsh_core::prelude::*;
use serde::Deserialize;

const PLACEHOLDER_ORIGIN: &str = "https://REPLACE.invalid";

/// The UI set exported for NSH tooling (`nsh.json` `"rust": "."`).
#[native_module("spike0-harness-windows/native")]
fn native(registry: &mut Registry) {
    registry.register::<App>();
}

#[derive(Debug, Clone, Deserialize, Default)]
struct SiteConfig {
    #[serde(default)]
    id: String,
    #[serde(default)]
    origin: String,
    #[serde(default)]
    signin_method: String,
    #[serde(default)]
    popup_expected: String,
    #[serde(default)]
    must_have: bool,
    #[serde(default)]
    platforms: Vec<String>,
    #[serde(default)]
    session_cookie_names: Vec<String>,
}

#[derive(Debug, Clone, Deserialize, Default)]
struct FileConfig {
    #[serde(default)]
    sites: Vec<SiteConfig>,
}

#[derive(Debug, Clone)]
struct Site {
    id: String,
    origin: String,
}

struct Boot {
    sites: Vec<Site>,
    selected: usize,
    popup_mode: String,
    error: Option<String>,
    notice: String,
}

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

fn read_config(path: &PathBuf) -> Result<Vec<Site>, String> {
    let text = std::fs::read_to_string(path)
        .map_err(|err| format!("cannot read config {}: {}", path.display(), err.kind()))?;
    let parsed: FileConfig =
        serde_json::from_str(&text).map_err(|_| "config is not valid JSON in the expected shape".to_owned())?;
    if parsed.sites.is_empty() {
        return Err("config has no sites[] entries".to_owned());
    }
    let mut sites = Vec::with_capacity(parsed.sites.len());
    for (index, entry) in parsed.sites.iter().enumerate() {
        let id = entry.id.trim();
        let origin = entry.origin.trim();
        if id.is_empty() || origin.is_empty() {
            return Err(format!("site #{} is missing id or origin", index + 1));
        }
        if origin == PLACEHOLDER_ORIGIN {
            return Err(format!("{id} still uses the placeholder origin REPLACE.invalid"));
        }
        if !origin.starts_with("https://") || origin.len() <= "https://".len() {
            return Err(format!("{id} origin must be an https:// URL"));
        }
        sites.push(Site {
            id: id.to_owned(),
            origin: origin.to_owned(),
        });
    }
    Ok(sites)
}

fn load_boot() -> Boot {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let mut error: Option<String> = None;
    let mut notice = String::new();

    let config_arg = arg_value(&args, "--config").or_else(|| std::env::var("SPIKE_CONFIG").ok());
    let config_path = match config_arg {
        Some(value) if !value.trim().is_empty() => PathBuf::from(value),
        _ => PathBuf::from("spike.local.json"),
    };

    let popup_arg = arg_value(&args, "--popup-mode")
        .or_else(|| std::env::var("SPIKE_POPUP_MODE").ok())
        .unwrap_or_else(|| "blocked".to_owned());
    let popup_mode = match popup_arg.trim() {
        "blocked" => "blocked".to_owned(),
        "second-view" => "second-view".to_owned(),
        other => {
            error = Some(format!(
                "unknown popup mode '{other}'; expected blocked or second-view"
            ));
            "blocked".to_owned()
        }
    };

    let probe_arg = arg_value(&args, "--probe-url").or_else(|| std::env::var("SPIKE_PROBE_URL").ok());
    if let Some(probe) = probe_arg.filter(|value| !value.trim().is_empty()) {
        let probe = probe.trim().to_owned();
        let is_local = probe.starts_with("http://localhost:")
            || probe.starts_with("http://127.0.0.1:")
            || probe == "http://localhost"
            || probe == "http://127.0.0.1";
        if !is_local {
            error = Some("probe URL must be http://localhost or http://127.0.0.1".to_owned());
        } else {
            notice = "probe mode: localhost probe URL loaded instead of config".to_owned();
            return Boot {
                sites: vec![Site {
                    id: "probe-local".to_owned(),
                    origin: probe,
                }],
                selected: 0,
                popup_mode,
                error,
                notice,
            };
        }
    }

    let (sites, selected) = match read_config(&config_path) {
        Ok(sites) => {
            let requested = arg_value(&args, "--site").or_else(|| std::env::var("SPIKE_SITE").ok());
            let selected = match requested {
                Some(wanted) => match sites.iter().position(|site| site.id == wanted.trim()) {
                    Some(index) => index,
                    None => {
                        error = Some(format!("requested site '{wanted}' is not in the config; using first site"));
                        0
                    }
                },
                None => 0,
            };
            (sites, selected)
        }
        Err(message) => {
            error = Some(format!("CONFIG ERROR: {message}"));
            (
                vec![Site {
                    id: "Site-1".to_owned(),
                    origin: PLACEHOLDER_ORIGIN.to_owned(),
                }],
                0,
            )
        }
    };

    Boot {
        sites,
        selected,
        popup_mode,
        error,
        notice,
    }
}

/// The application's root component.
#[component]
pub fn App() -> impl IntoElement {
    let boot = load_boot();
    let selected_index = boot.selected;
    let initial_origin = boot
        .sites
        .get(selected_index)
        .map(|site| site.origin.clone())
        .unwrap_or_else(|| PLACEHOLDER_ORIGIN.to_owned());
    let sites = Rc::new(boot.sites);
    let selected = signal(selected_index);
    let current_url = signal(initial_origin);
    let popup_mode = signal(boot.popup_mode);
    let banner = signal(boot.error.unwrap_or_default());
    let notice = signal(boot.notice);
    let status = signal(String::from("ready"));

    if !banner.get().is_empty() {
        log::error!("{}", banner.get());
    }
    if popup_mode.get() == "second-view" {
        log::warn!(
            "popup mode second-view requested; stock NSH v0.11.0 blocks NewWindowRequested, so popup handoff is unavailable"
        );
    }

    let site_list = Rc::clone(&sites);
    let window_title = move || {
        let active = site_list
            .get(selected.get())
            .map(|site| site.id.as_str())
            .unwrap_or("Site-?");
        format!(
            "Strophe Spike 0 Harness | {} | {} | popup={}",
            active,
            if banner.get().is_empty() {
                "local config"
            } else {
                "CONFIG ERROR placeholder"
            },
            popup_mode.get()
        )
    };

    let content_sites = Rc::clone(&sites);
    let content = move || {
        let nav_sites = Rc::clone(&content_sites);
        let error_sites = Rc::clone(&content_sites);
        let site_buttons = (0..content_sites.len()).map(|index| {
            let site_id = content_sites[index].id.clone();
            let origin = content_sites[index].origin.clone();
            let label = site_id.clone();
            view()
                .px(px(10.0))
                .py(px(6.0))
                .rounded(px(6.0))
                .bg(rgb(0x1f2937))
                .on_press(move || {
                    selected.set(index);
                    current_url.set(origin.clone());
                    status.set(format!("selected {site_id}"));
                    log::info!("selected {site_id}");
                })
                .child(text(move || label.clone()).text_color(rgb(0xffffff)))
        });

        view()
            .flex_1()
            .bg(rgb(0xffffff))
            .child(
                view()
                    .flex_row()
                    .items_center()
                    .gap_2()
                    .p(px(10.0))
                    .bg(rgb(0x111827))
                    .child(
                        text("Strophe Spike 0 Harness | one view | default UA | JS+DOM storage on")
                            .text_color(rgb(0xffffff)),
                    )
                    .child(site_buttons),
            )
            .child(
                view()
                    .flex_row()
                    .items_center()
                    .gap_3()
                    .px(px(10.0))
                    .py(px(6.0))
                    .bg(rgb(0xf3f4f6))
                    .child(text(move || {
                        if banner.get().is_empty() {
                            if notice.get().is_empty() {
                                format!("popup mode: {}", popup_mode.get())
                            } else {
                                format!("popup mode: {} | {}", popup_mode.get(), notice.get())
                            }
                        } else {
                            format!("{} | placeholder origin REPLACE.invalid only", banner.get())
                        }
                    })
                    .text_color(move || {
                        if banner.get().is_empty() {
                            rgb(0x111827)
                        } else {
                            rgb(0xb91c1c)
                        }
                    })
                    .flex_1())
                    .child(
                        view()
                            .px(px(8.0))
                            .py(px(4.0))
                            .rounded(px(4.0))
                            .bg(rgb(0xe5e7eb))
                            .on_press(move || {
                                if popup_mode.get() == "blocked" {
                                    popup_mode.set("second-view".to_owned());
                                    log::warn!("popup mode second-view requested; stock NSH v0.11.0 blocks NewWindowRequested");
                                    status.set(
                                        "second-view requested: popup handoff unavailable in stock NSH v0.11.0".to_owned(),
                                    );
                                } else {
                                    popup_mode.set("blocked".to_owned());
                                    log::info!("popup mode blocked");
                                    status.set("blocked mode".to_owned());
                                }
                            })
                            .child(text(move || {
                                if popup_mode.get() == "blocked" {
                                    "Switch popup mode: blocked -> second-view".to_owned()
                                } else {
                                    "Switch popup mode: second-view -> blocked".to_owned()
                                }
                            })),
                    ),
            )
            .child(
                view().px(px(10.0)).py(px(4.0)).bg(rgb(0xf9fafb)).child(
                    text(move || format!("status: {}", status.get())).text_color(rgb(0x374151)),
                ),
            )
            .child(
                web_view(move || current_url.get())
                    .flex_1()
                    .java_script_enabled(true)
                    .incognito(false)
                    .on_navigation_state_change(move |nav: &WebNavigation| {
                        if !nav.loading {
                            let label = nav_sites
                                .get(selected.get())
                                .map(|site| site.id.clone())
                                .unwrap_or_else(|| "Site-?".to_owned());
                            log::info!("page load finished for {label}");
                            status.set(format!(
                                "loaded {label} | popup={}",
                                popup_mode.get()
                            ));
                        }
                    })
                    .on_error(move |_message: &str| {
                        let label = error_sites
                            .get(selected.get())
                            .map(|site| site.id.clone())
                            .unwrap_or_else(|| "Site-?".to_owned());
                        log::error!("page load failed for {label} (details redacted)");
                        status.set(format!("load failed for {label} (details redacted)"));
                    }),
            )
    };

    app_window()
        .id("main")
        .title(window_title)
        .content(content)
}
