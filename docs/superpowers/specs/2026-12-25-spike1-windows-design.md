# Spike 1 Windows completion design

Date: 25 December 2026. Companion to `docs/Spike_plan.md` (Spike 1) and
`docs/Multi-profile_container_browser_shell_architecture_design.md` (sections 3 and 7).

## Intent and why

Spike 0 is GO on Windows and Android (`results/0-result.md`), and Spike 0b is not
needed. Spike 1 must prove that a small patch on NSH v0.11.0 can bind WebView2
profiles, hold the isolation matrix, fail closed, and leave input and layering
intact. Its output is `results/1-result.md` with a pass table, a patch table and
measurements.

A previous run left work uncommitted: `harness-spike1-windows/`, three NSH patches
(`patches/nsh-v0.11.0/`) and a small `probe-server/probe_server.py` change
(`probe_seq`, popup `auto=1`). Nothing in CI builds or runs it, and no step creates
`vendor/nsh` that the harness `Cargo.toml` points at.

## Review findings that shape this design

1. Days 2 and 3 are mostly built in the uncommitted harness: three bound views,
   read-back check, profile paths, bridge removed, probes for every storage type,
   downloads, popup and permission observations. A local `cargo build --release`
   on this machine is the first real compile check.
2. The fork bans the engine `Default` profile name, so the harness "Default" slot is
   a third named profile (`S1_<run>_Default`). Keep this: the product must have no
   path to the engine Default at all. The result doc must say what the slot covers.
3. `NewWindowRequested` is still hard-blocked (`SetHandled(true)`), so the harness
   records "blocked" and passes that check. Day 4 asks for popups in the same
   profile, and design section 7 asks for the popup to read the opener's stores.
4. Camera and microphone requests are auto-denied by NSH when the app declares no
   `capabilities.webview.media`; the harness only records the outcome. There is no
   per-profile, per-origin prompt hook.
5. Day 2 asks for a forced binding failure that asserts no view exists, and day 4
   asks for prototypes or estimates for cookie health read, suspend plus memory
   target, and profile delete. None exist yet.
6. There is no CI job for Spike 1, so nothing runs the harness unattended.

## Goals

- A repeatable Spike 1 build: `tools/setup-nsh.sh` materializes `vendor/nsh` from the
  pinned NSH tarball (commit `02c8f4f`), checks its SHA-256, and applies
  `patches/nsh-v0.11.0/*.patch` in order.
- A fork patch 0004, confined to `nsh-platform-windows`, that adds:
  - opt-in popups: the view leaves `NewWindowRequested` unhandled so WebView2 opens
    its own popup window in the same environment and profile;
  - an opt-in permission prompt hook: camera and microphone requests are deferred,
    queued for the app, and answered by the app per request;
  - host controls for cookie names, memory usage target, TrySuspend and profile
    delete, exposed to the harness so the patch table has measured line counts.
- Harness coverage for popup inheritance, permission asked again in B, cookie names
  per slot, and a `fail-closed` phase that binds slot A to the banned `Default`
  name and asserts that no view exists for A while B and Default still bind.
- A `windows-spike1` CI job that builds the patched NSH harness, starts the probe
  server, runs phase `first`, kills the harness, runs phase `restore` and
  `fail-closed`, and fails unless every verdict is PASS.
- `results/1-result.md` and the Spike 1 runbook state what CI proves and what the
  owner must measure by hand (input checklist, switch latency with camera check,
  RAM, real-site sign-in).

## Non-goals

- No NSH core prop or new NSH window type for popups. Same-handler parity for a
  popup (an NSH-hosted second view via `SetNewWindow`) is estimated in the patch
  table, not built.
- No Android work in this design. Spike 2 gets its own design and plan after
  Spike 1 passes.
- No product code, no MD3 tokens, no shell UI.
- No latency, RAM or input measurements invented by CI.

## Anti-goals

- Never pass the run by treating "popup blocked" or "permission not asked" as
  acceptable outcomes again.
- Never let a view bind to the engine Default profile or read back a profile that
  differs from the requested one.
- Never record real URLs, account names or cookie values in results or logs.

## Approaches considered

1. **NSH-core integration** of popup and permission props (new `popups` prop, new
   events/ops so the app owns popup windows and permission prompts in core).
   Faithful to the product, but it touches `nsh-core`, the JS bindings and every
   platform; too large for the Spike 1 timebox and it would blur the patch-size
   measurement.
2. **Platform-only host controls in the Windows fork** (picked). All new code lives
   in `nsh-platform-windows::native::web`, behind the existing profile registry.
   Popups use WebView2's own default popup, which shares the environment and
   profile; permissions use `ICoreWebView2Deferral` and a small queue polled by the
   app; cookie names, memory target, TrySuspend and delete wrap WebView2 COM calls
   on the existing handles. The harness drives them, so CI measures real behavior.
3. **Observation only**: keep the blocked popup, record "denied" for permissions,
   and estimate the rest. Cheapest, but it leaves day 4 without evidence and the
   harness verdict is weaker than the plan asks.

## Design

### Fork patch 0004 (`patches/nsh-v0.11.0/0004-windows-host-controls.patch`)

All of it is inside `crates/nsh-platform-windows/src/native/web.rs`, re-exported
from `lib.rs` and `native.rs` next to `web_view_profile_info`.

```rust
pub struct PermissionPrompt {
    pub id: u64,
    pub node: NodeId,
    pub profile_name: String,
    pub origin: String,   // scheme + host + port only, never path or query
    pub kind: String,     // "camera" | "microphone"
}
pub fn web_view_set_popups(node: NodeId, allow: bool);
pub fn web_view_set_permission_prompt(node: NodeId, enabled: bool);
pub fn web_view_pending_permissions() -> Vec<PermissionPrompt>;
pub fn web_view_answer_permission(id: u64, allow: bool) -> Result<(), String>;
pub fn web_view_cookie_names_request(node: NodeId, uri: &str) -> Result<u64, String>;
pub fn web_view_cookie_names_take(request: u64) -> Option<Result<Vec<String>, String>>;
pub fn web_view_set_memory_target(node: NodeId, low: bool) -> Result<(), String>;
pub fn web_view_try_suspend(node: NodeId) -> Result<(), String>;
pub fn web_view_try_suspend_result(node: NodeId) -> Option<bool>;
pub fn web_view_delete_profile(node: NodeId) -> Result<(), String>;
```

Rules:

- Settings (popups, prompt mode) are keyed by `NodeId` and cleared when the view is
  forgotten or closes.
- Popup: if popups are allowed for the node and the URL passes `allows(&url, false)`,
  the handler returns without `SetHandled(true)`. Otherwise it blocks as before.
- Permission prompt: when prompt mode is on for the node, the camera and microphone
  handler takes a deferral, queues `PermissionPrompt` and returns. Answering calls
  `SetState(ALLOW|DENY)` and then `Deferral.Complete()`. Without prompt mode, the
  existing auto-allow/auto-deny behavior stays.
- Cookie names: uses `ICoreWebView2_2::CookieManager().GetCookies(uri, handler)` and
  returns only cookie names, never values.
- Memory target uses `ICoreWebView2_19::SetMemoryUsageTargetLevel` (Low/Normal);
  TrySuspend uses `ICoreWebView2_3::TrySuspend`; profile delete uses
  `ICoreWebView2_13::Profile()` cast to `ICoreWebView2Profile8::Delete()`. Each
  returns a plain error string when the runtime lacks the interface. These are
  prototype-level wrappers; their failure modes and limits go in the patch table.

### Fork patch 0005 (`patches/nsh-v0.11.0/0005-windows-extra-browser-args.patch`)

`start_environment` reads `STROPHE_WEBVIEW_EXTRA_ARGS` and, when no custom scheme
options exist, passes those arguments to `CoreWebView2EnvironmentOptions`. CI sets
it to `--use-fake-device-for-media-stream` so `getUserMedia` reaches the permission
prompt on a runner with no camera. It is applied only when scheme options are
absent; the harness uses no custom schemes.

### Harness (`harness-spike1-windows/src/lib.rs`)

- New phase `fail-closed` (`--phase fail-closed`): slot A requests profile name
  `Default`, slots B and Default request their valid names. PASS requires: a profile
  error on slot A, `web_view_profile_info(node_A)` is `None`, and profile info exists
  for B and Default. Writes its own verdict file.
- Phase `first` step list gains:
  - after setting A and B and probing them: cookie-name check for A, B and Default
    on the origin (`probe_script_<run>` present in A only);
  - popup step enables popups on A, opens `/popup?auto=1`, expects an open
    `window.open` and at least one child report; PASS needs the server popup check
    for A to be ok;
  - permission becomes two steps: A requests camera and microphone and the harness
    answers every pending A request with allow; then B requests and the harness
    answers every pending B request with deny. PASS requires outcome `granted` for A
    and `denied` for B. The harness keeps its own grant key (`profile name`,
    `origin`, `kind`) to show the grant is per profile and origin.
- Phase `restore` adds a host-control check: set memory target Low on a non-visible
  step is not possible with three live views, so it only records that the API is
  callable (returns Ok) and records TrySuspend/profile-delete as pending prototypes.
  The verdict keeps those as `pending_items` with line counts, not passes.
- Step timeouts and fail-closed behavior stay as they are.

### Build and CI

- `tools/setup-nsh.sh`: downloads the NSH tarball for commit `02c8f4f`,
  checks SHA-256 `22a43f32f5fac5b3c96f397f5e32047b8d1344b47e557d6a038e87c9a9dd3d7f`,
  extracts to `vendor/nsh`,   verifies the commit tree, and applies patches 0001 to 0005 with `git apply`.
- `.github/workflows/spike1-ci.yml` adds a `windows-spike1` job on
  `windows-latest`: setup Python and Rust, setup NSH, cache cargo,
  `cargo build --release`, start the probe server with a state file in
  `$RUNNER_TEMP`, run `fail-closed`, run `first` in the background with
  `--ready-file`, kill it, run `restore`, then `tools/check_spike1_verdicts.py`
  fails unless all verdict JSON files have `overall == PASS`; artifacts upload
  always.

### Owner-only work left in `results/1-result.md`

Input checklist, 100-switch warm/cold latency with camera check, RAM curve, real
Site-1 sign-in and the final GO/NO-GO decision. A runbook section lists the exact
commands.

## Constraints

- Pin NSH at v0.11.0, commit `02c8f4fbae450c705340178e1ce34e49a44961c8`.
- No URLs, account names, cookie values or tokens in logs or results.
- No user-agent changes, no anti-detection, no page scripts from the shell.
- Keep fork changes in one patch per concern, no reformatting.
