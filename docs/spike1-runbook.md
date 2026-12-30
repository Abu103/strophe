# Spike 1 runbook: Windows

Owner procedure for Spike 1 in `docs/Spike_plan.md` section 5. Timebox: 5 days.
Design: `docs/superpowers/specs/2026-12-25-spike1-windows-design.md`.

Rules: Site-N labels only; no URLs, tokens, account names or cookie values in
results, logs or chat. No user-agent changes, no anti-detection, no page scripts
from the shell. All builds run on GitHub Actions, not on the owner laptop.

## 1. What CI runs (automated evidence)

Workflow `.github/workflows/spike1-ci.yml`, job `windows-spike1`, on
`windows-latest`. It does:

1. `tools/setup-nsh.sh`: downloads NSH at commit `02c8f4f` (tarball SHA-256
   checked), extracts to `vendor/nsh`, applies `patches/nsh-v0.11.0/*.patch`.
2. Builds `harness-spike1-windows` in release mode.
3. Starts `probe-server/probe_server.py` on 127.0.0.1 ports 8750 and 8751 with
   `STROPHE_WEBVIEW_EXTRA_ARGS=--use-fake-device-for-media-stream`.
4. Phase `fail-closed`: slot A asks for the banned engine `Default` profile.
   Verdict `fail-closed.json` passes only when slot A has no view and slots B and
   Default bind.
5. Phase `first`: three bound views run the isolation matrix (script and HttpOnly
   cookies, localStorage, sessionStorage, IndexedDB, Cache Storage, service
   worker, HTTP cache), the `window.nsh` bridge check, cookie-name check, camera
   and microphone prompt in A (allowed) and B (asked again, denied), popup in A
   (`window.open` child reads A's stores), and download auth for A, B and
   Default. It writes `phase1.json` and a ready file, then CI kills it.
6. Phase `restore`: relaunches with the same profile names, checks every probe
   again, checks profile paths match phase 1, and checks downloads, popup and
   permission reports. Verdict `restore.json`.
7. `tools/check_spike1_verdicts.py` fails the job unless all three verdicts are
   `PASS`. Artifacts: `spike1-windows-report` and the release harness exe
   `spike1-harness-windows-exe`.

The harness "Default" slot is a third named profile (`S1_<run>_Default`). The fork
bans the engine `Default` profile name, so no view can bind to it. Record this in
`results/1-result.md`.

## 2. Owner-only measurements (not automated)

Run on the owner Windows machine (10 1809 or later, WebView2 Runtime present).
Download the CI artifact `spike1-harness-windows-exe` or build on a runner; do
not compile locally. Start the probe server on 127.0.0.1:8750/8751 and set
`STROPHE_WEBVIEW_EXTRA_ARGS=--use-fake-device-for-media-stream` for the
permission check.

1. **Input checklist:** typing, IME, touch, pen if available, drag and drop,
   shortcuts while the page has focus, dialogs over the page, file picker,
   downloads, fullscreen, display-scale change. Record pass or fail per item and
   any regression and the patch item that would own it.
2. **Switch latency:** local pages with one solid color per profile. Warm (view
   live) and cold (view not created) switches, 100 measured switches after one
   warm-up, release build. Report p50, p95, max. Film 10 switches per case with a
   120 fps or faster camera; if camera and instrumented numbers differ by more
   than a frame, the camera wins. Pass: warm p95 at most 100 ms, cold at most 1 s.
3. **RAM:** 1, 2, 4, 8, 16 live views, 30 s idle, 3 runs, median, plus marginal
   cost per view. Sum private bytes over the app process and WebView2 processes
   from `GetProcessInfos`.
4. **Real site:** sign in to Site-1 in profile A on Windows, confirm B and Default
   stay signed out, kill and relaunch, confirm A is still signed in. Record Site-1
   label only.
5. **Patch table:** fill `results/1-result.md` from
   `patches/nsh-v0.11.0/*.patch` line counts. Items 0004 exposes as prototypes
   (cookie names, memory target, TrySuspend, profile delete) are marked measured
   or estimated with their limits. Same-handler popup parity (WebView2 default
   popup vs `SetNewWindow` with an NSH-hosted view) is an estimate.
6. **Decision:** write GO / NO-GO / GO WITH CHANGES in `results/1-result.md`.
   Pass: section 3 isolation holds, fails closed, no checklist regression, warm
   p95 at most 100 ms, cold at most 1 s, every patch item measured or estimated.
