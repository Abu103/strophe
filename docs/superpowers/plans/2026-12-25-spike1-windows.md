# Spike 1 Windows Completion Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Finish Spike 1 on Windows: patched-NSH build script, host-control patch 0004, harness coverage for popup, permission prompt, cookie names and fail-closed, and a CI job that runs it all.

**Architecture:** All new engine code lives in `nsh-platform-windows::native::web` (patch 0004) and is driven by `harness-spike1-windows` through a small exported API. CI materializes `vendor/nsh` from the pinned tarball, applies patches 0001 to 0004, builds the harness, and runs its three phases against the local probe server.

**Tech Stack:** Rust (MSVC), WebView2 via `webview2-com 0.39`, NSH v0.11.0 fork, Python probe server, GitHub Actions `windows-latest`.

**Spec:** `docs/superpowers/specs/2026-12-25-spike1-windows-design.md`

## Global Constraints

- NSH pin: tag `v0.11.0`, commit `02c8f4fbae450c705340178e1ce34e49a44961c8`, tarball SHA-256 `22a43f32f5fac5b3c96f397f5e32047b8d1344b47e557d6a038e87c9a9dd3d7f`.
- Never bind a view to the engine `Default` profile; missing, `Default` or mismatched read-back must destroy the controller and create no page.
- No real URLs, account names, tokens or cookie values in logs, results or artifacts.
- No user-agent changes, no anti-detection, no page scripts from the shell.
- Probe server stays Python standard library only; harness logs stay Site/slot only.

## Review Focus

- A popup window opened by the page must read the opener profile's stores and must not leak them to B, Default or the engine Default profile.
- A permission prompt answer must apply to exactly one request on exactly one view; answering for A must not answer B's request.
- Popup or prompt mode left off on a node must keep stock NSH behavior (blocked, auto-deny).
- Any pending deferral when the view closes must be completed or dropped so the page does not hang.
- Cookie names from `GetCookies` must never include values and must fail cleanly when the runtime lacks the interface.

---

### Task 1: Materialize the pinned NSH fork with a script

**Files:**
- Create: `tools/setup-nsh.sh`
- Modify: `.gitignore` (`vendor/nsh/` already ignored)
- Test: run the script into a temp `VENDOR_DIR`, then `cargo build --release --manifest-path harness-spike1-windows/Cargo.toml` (shared with Task 2).

**Interfaces:**
- Produces: `vendor/nsh/` containing patched NSH v0.11.0 with patches 0001..0004 applied, usable by `harness-spike1-windows/Cargo.toml` (`path = "../vendor/nsh/..."`).

- [ ] **Step 1: Write `tools/setup-nsh.sh`**

  Bash, `set -euo pipefail`. Variables: `NSH_COMMIT=02c8f4fbae450c705340178e1ce34e49a44961c8`, `NSH_TARBALL_SHA256=22a43f32f5fac5b3c96f397f5e32047b8d1344b47e557d6a038e87c9a9dd3d7f`, `VENDOR_DIR=${VENDOR_DIR:-vendor/nsh}` (resolve relative to repo root). Download `https://github.com/longbridge/nsh/archive/$NSH_COMMIT.tar.gz` to a temp file, `sha256sum -c`, extract, move the single top folder to `$VENDOR_DIR`, then `git apply --directory` is not needed: run `git apply -p1 <patch>` inside `$VENDOR_DIR` for each `patches/nsh-v0.11.0/*.patch` sorted. If `$VENDOR_DIR/.strophe-patched` equals the commit and all patches, skip the download (idempotent). Exit non-zero on any failure.

- [ ] **Step 2: Run the script**

  `bash tools/setup-nsh.sh` and check `vendor/nsh/.strophe-patched` and that `git diff --stat` style check shows the patch files applied (`grep -c profile_name vendor/nsh/crates/nsh-core/src/mount.rs` ≥ 1).

---

### Task 2: Fork patch 0004 — popups, permission prompt, host controls

**Files:**
- Modify (in the fork, then export the diff): `patches/nsh-v0.11.0/0004-windows-host-controls.patch`
- Source edited for the diff: `vendor/nsh/crates/nsh-platform-windows/src/native/web.rs`, `native.rs`, `lib.rs`
- Test: `cargo build --release --manifest-path harness-spike1-windows/Cargo.toml`

**Interfaces:**
- Produces (exported from `nsh_platform_windows`): `PermissionPrompt { id, node, profile_name, origin, kind }`, `web_view_set_popups(node, allow)`, `web_view_set_permission_prompt(node, enabled)`, `web_view_pending_permissions() -> Vec<PermissionPrompt>`, `web_view_answer_permission(id, allow) -> Result<(), String>`, `web_view_cookie_names_request(node, uri) -> Result<u64, String>`, `web_view_cookie_names_take(request) -> Option<Result<Vec<String>, String>>`, `web_view_set_memory_target(node, low) -> Result<(), String>`, `web_view_try_suspend(node) -> Result<(), String>`, `web_view_try_suspend_result(node) -> Option<bool>`, `web_view_delete_profile(node) -> Result<(), String>`.

- [ ] **Step 1: Add node settings and registries**

  `Mutex<HashMap<NodeId, bool>>` for popups and prompt mode; `Mutex<HashMap<u64, PendingPermission>>` (args + deferral + `PermissionPrompt`) with `AtomicU64` ids; `Mutex<HashMap<u64, Result<Vec<String>, String>>>` for cookie requests; `Mutex<HashMap<NodeId, bool>>` for suspend results. Clear the per-node entries in `forget_profile`.

- [ ] **Step 2: Popup handler**

  In the `NewWindowRequested` handler, after computing `url` and `item`: if popups are allowed for `item.id` and `item.allows(&url, false)`, return `Ok(())` without `SetHandled(true)`; else keep the current `SetHandled(true)` and refusal path. Update the comment to say the default popup shares the environment and profile and has no NSH handlers.

- [ ] **Step 3: Permission prompt handler**

  In `PermissionRequested`, for camera/microphone only: if prompt mode is on for the node, take `GetDeferral()`, read `Uri()`, reduce it to origin (`scheme://host[:port]`, no path or query), push `PendingPermission` keyed by a new id, write the `PermissionPrompt`, and return `Ok(())` without setting a state. Otherwise keep the current allow/deny code. `web_view_answer_permission` removes the entry, calls `SetState(ALLOW/DENY)`, then `Deferral.Complete()`. Unknown id returns `Err("unknown permission request")`.

- [ ] **Step 4: Host controls**

  - Cookie names: `web_view_cookie_names_request` looks up the live webview handle registration, casts to `ICoreWebView2_2`, calls `CookieManager().GetCookies(uri, GetCookiesCompletedHandler)`, stores `Ok(names)` or `Err(message)`; `web_view_cookie_names_take` removes and returns it. Names only, via `Name()`.
  - Memory target: set `COREWEBVIEW2_MEMORY_USAGE_TARGET_LEVEL_LOW` or `..._NORMAL` through `ICoreWebView2_19`.
  - Suspend: `ICoreWebView2_3::TrySuspend(TrySuspendCompletedHandler)` stores the bool result per node.
  - Delete profile: `ICoreWebView2_13::Profile()` cast to `ICoreWebView2Profile8`, then `Delete()`.
  - All return `Err` strings on missing interface or COM error.

- [ ] **Step 5: Re-export and export the patch**

  Re-export the API from `native.rs` and `lib.rs` under `#[cfg(feature = "webview")]`. Generate `patches/nsh-v0.11.0/0004-windows-host-controls.patch` as the diff of patch 0004 only (apply 0001..0003 to a clean checkout, commit or stash, diff after edits). Re-run `bash tools/setup-nsh.sh` from clean and build.

- [ ] **Step 6: Build check**

  `cargo build --release --manifest-path harness-spike1-windows/Cargo.toml` → exit 0.

---

### Task 3: Harness coverage — fail-closed, cookie names, popup, permissions

**Files:**
- Modify: `harness-spike1-windows/src/lib.rs`
- Test: local run of the harness with the probe server (Task 5 command).

**Interfaces:**
- Consumes: the Task 2 API and existing probe endpoints `/popup?auto=1`, `/perm?auto=1`, `/results`, `/report`.
- Produces: verdict JSON `overall == "PASS"` for phases `fail-closed`, `first` (phase1 file) and `restore`.

- [ ] **Step 1: `Phase::FailClosed`**

  CLI `--phase fail-closed`, output path `--out`. Slot A profile name is `Default` (case-insensitive banned); B and Default use the derived valid names. Tick waits up to 30 s. Verdict PASS when: slot A has an engine error string containing `profileName` or `profile read-back` or `profile`, `web_view_profile_info(node_A)` is `None`, and both B and Default have `ProfileInfo` with their expected names. Write verdict and quit.

- [ ] **Step 2: Cookie-name step**

  After step 8 (probe A after B set), add a step that calls `web_view_cookie_names_request` for A, B, Default on the origin, polls `take` until all three answer or 20 s timeout, and checks: A contains `probe_script_<run>`, B and Default do not. Store in verdict `cookie_names: {ok, A_has_script_cookie, B_has_script_cookie, Default_has_script_cookie}`. Any error is FAIL.

- [ ] **Step 3: Popup step with opt-in**

  Before navigating `/popup?auto=1`, call `web_view_set_popups(node_A, true)`. Wait for a `popup-open` report from A with `via == "window.open"` and `blocked == false`, and at least one `popup` child report from A. Do not accept "blocked". Set `popups` verdict from `popup_summary` and require server checks `popup:A:*` ok.

- [ ] **Step 4: Permission steps**

  Replace the single permission observation with two steps. Enable prompt mode on A and B. Step A: navigate A to `/perm?auto=1&...`; every tick drains `web_view_pending_permissions()`: for A, allow when the grant key `(profile_name, origin, kind)` is absent (then record it), else allow; for any other node, deny. Wait for an A `perm` report with `outcome == "granted"`. Step B: navigate B to `/perm?auto=1...`; pending B requests are denied; wait for a B `perm` report with `outcome == "denied"`. Verdict `permission_prompt: {A: granted, B: denied, B_was_asked: true, grants: [...]}`; PASS only when both are met and at least one pending request with B's profile arrived.

- [ ] **Step 5: Host-control callability**

  Before completing restore, call `web_view_set_memory_target(node_A, false)` and record `Ok`/`Err`. Record `web_view_try_suspend`, `web_view_delete_profile`, `web_view_cookie_names_request` as exposed prototypes with their line counts in `pending_items`; do not mark them as passes.

- [ ] **Step 6: Verdict composition**

  `overall` PASS requires existing checks plus `cookie_names.ok`, popup status PASS (not BLOCKED), permission prompt PASS. Popup "BLOCKED" becomes FAIL. Update `pending_items` to list only unmeasured items: input checklist, latency with camera, RAM soak, real-site sign-in, same-handler popup parity, suspend/delete exercised at lifecycle level.

---

### Task 4: CI job `windows-spike1`

**Files:**
- Modify: `.github/workflows/spike-ci.yml`

**Interfaces:**
- Consumes: `tools/setup-nsh.sh`, harness CLI flags `--run --phase --port --out --ready-file --phase1`, probe server `--main-port --second-port --state-file`.

- [ ] **Step 1: Add job `windows-spike1`** on `windows-latest` with: checkout, Python 3.12, Rust stable, setup NSH (`bash tools/setup-nsh.sh`), cargo cache keyed on `vendor` hash and harness `Cargo.toml`, `cargo build --release --manifest-path harness-spike1-windows/Cargo.toml`, check exe exists.

- [ ] **Step 2: Run the phases**

  Start probe server (`python probe-server/probe_server.py --main-port 8750 --second-port 8751 --state-file "$RUNNER_TEMP/probe-state.json"`), wait for `/`. Run `fail-closed` synchronously; run `first` with `Start-Process` and `--ready-file "$RUNNER_TEMP/ready.txt"`, wait up to 240 s for the file, kill the harness, then run `restore --phase1 <phase1.json>`. Put all phase steps in one `pwsh` step so the probe server stays alive.

- [ ] **Step 3: Parse and fail closed**

  Python (or pwsh) check: every verdict JSON (`fail-closed.json`, `phase1.json`, `restore.json`) has `overall == "PASS"` (phase1 also `phase1_complete == true`); print a short summary; exit 1 otherwise. Upload artifacts always: verdict JSONs, probe state and logs, harness logs.

---

### Task 5: Local verification

- [ ] **Step 1: Start the probe server** on 127.0.0.1:8750/8751 with a state file in temp.
- [ ] **Step 2: Run `fail-closed`**; expect exit 0 and verdict PASS.
- [ ] **Step 3: Run `first`** in the background, wait for ready file, kill the exe, run `restore`; expect PASS in restore json with isolation PASS (8 store/cache groups, 3 slots).

### Task 6: Result and runbook updates

**Files:**
- Modify: `results/1-result.md`, `docs/spike0-runbook.md` (add a Spike 1 section) or new `docs/spike1-runbook.md`, `docs/Spike_plan.md` only if a pass line changes (it does not).

- [ ] **Step 1: Patch table** rows: fill Item/Files/Lines/Done-or-estimated/Rebase risk from actual patches 0001..0004 and `git apply --stat`.
- [ ] **Step 2: Runbook** lists CI job, verdict artifacts, and the owner manual steps (input checklist, latency warm/cold/restart with 120 fps camera, RAM 1/2/4/8/16, real Site-1 sign-in, final decision in `results/1-result.md`).
- [ ] **Step 3: Note** in `results/1-result.md` observations that the Default slot is a third named profile because the fork bans the engine Default.
