# Spike 1 result: Windows

Date: 28 December 2026
Harness commit: bbc641c (profile isolation harness and CI fixes); repeat run on ec8925f
NSH commit (expected pinned v0.11.0, commit 02c8f4f, plus patch commits): 02c8f4fbae450c705340178e1ce34e49a44961c8 (tag v0.11.0) plus patches/nsh-v0.11.0/0001 to 0005, applied in CI by tools/setup-nsh.sh
Engine versions (Windows build, WebView2 Runtime version): Windows Server 2025 10.0.26100 (GitHub runner image win25-vs2026/20261213.340); WebView2 Runtime 158.0.4370.61 (recorded in CI artifact results/spike1/webview2-version.txt from run 52236026742)
Device class (Windows machine): GitHub hosted windows-latest runner, not the owner laptop
Baseline sample size, cold start and input checklist recorded (yes / no): no (owner manual; see section 3)

## Pass table

| Pass line | Target | Measured | Met |
| --- | --- | --- | --- |
| Isolation proof per storage type (design section 3) | every row isolated with positive control in A | Script cookie, HttpOnly cookie, localStorage, sessionStorage, IndexedDB, Cache Storage, service worker and HTTP cache all PASS in the server verdict; A positive control PASS; B and Default isolated; sessionStorage present in A and B before kill and absent after relaunch (per view), as design section 3 states; HTTP cache server hits 1 for each of A, B and Default; popup child (window.open and target=_blank) reads opener scriptCookie, localStorage, IndexedDB and Cache Storage; downloads authorized in A and B with each own cookie, Default unauthorized with empty cookies; permission prompt A granted and B asked then denied; `window.nsh` undefined in all slots. Verdicts fail-closed.json, phase1.json and restore.json PASS in runs 52233104577, 52236026742 and the owner Windows host rerun ownerwin1230174049 (CI run 52745715963) | Yes (automated localhost probes, CI and owner Windows host) |
| Binding fails closed | forced failure creates no view | Phase fail-closed asks slot A for banned profileName `Default`; engine rejects it (`profileName must not be the engine Default profile`), slot A has no view, slots B and Default bind to their named profiles; fail-closed.json PASS. Engine read-back is enforced on every view in patch 0002; forced read-back mismatch remains owner/manual | Yes (forced banned profile; owner host rerun PASS); read-back mismatch forced test pending |
| Input checklist | no regression: typing, IME, touch, pen if available, drag and drop, shortcuts while page has focus, dialogs over page, file picker, downloads, fullscreen, display-scale change | not measured in CI | Pending owner manual |
| Warm switch latency | p95 at most 100 ms over 100 switches after one warm-up; camera check recorded | not measured in CI | Pending owner manual |
| Cold switch latency | p95 at most 1 s over 100 switches after one warm-up; camera check recorded | not measured in CI | Pending owner manual |
| Patch size | every patch item measured or estimated | all five patches counted below; implemented items measured, remaining items estimated | Yes (table below; lifecycle items estimated) |
| Engine-level proof | ProfileName read back and distinct ProfilePath per profile | Profile names S1_<run>_A, S1_<run>_B and S1_<run>_Default read back from WebView2; three distinct WV2Profile_* paths; same paths after kill and relaunch; non-zero controller and webview handles; no view uses engine Default profile | Yes |

## Patch table

| Item | Files | Lines | Done or estimated | Rebase risk |
| --- | --- | --- | --- | --- |
| Profile selection at controller creation (profileName prop, set at CreateCoreWebView2ControllerOptions, read back, destroy and fail closed on mismatch, reject engine Default) | nsh-core/src/ops.rs, mount.rs, core/helpers.rs, core/props.rs, element/host.rs; nsh-platform-windows/src/native/web.rs | 0001: +27 -0; 0002: +169 -20 | Done; automated fail-closed and engine read-back PASS | Medium (web.rs controller creation) |
| Web view handle access (raw controller/webview handles and read-back profile facts) | nsh-platform-windows/src/lib.rs, native.rs, native/web.rs | included in 0002 (+169 -20) | Done; harness reads handles and profile facts in phase1 and restore | Medium |
| Cookie health read API (cookie names only, UI thread dispatch) | nsh-platform-windows/src/lib.rs, native.rs, native/web.rs | included in 0004 (+407 -21 across all host controls) | Prototype done; cookie_names_api ok; names only, values never leave; host_controls check included in restore PASS | Medium-high |
| Suspend and profile delete | nsh-platform-windows/src/native/web.rs | included in 0004 | API exposed and dispatch-safe; lifecycle test pending owner manual | Medium |
| NewWindowRequested popup handling | nsh-platform-windows/src/native/web.rs | included in 0004 | Prototype done: opted-in view leaves NewWindowRequested to WebView2 default popup in same environment/profile; child reads shared stores; same-handler parity estimated pending | High |
| Remove window.nsh script bridge | nsh-platform-windows/src/native/web.rs | 0003: +1 -45 | Done; typeof window.nsh undefined in A, B and Default | Low |
| Permission prompt per profile and origin | nsh-platform-windows/src/native/web.rs; harness-spike1-windows/src/lib.rs | included in 0004; harness denies B and allows A | Prototype done; A camera and microphone granted, B asked again and denied; real hardware prompt UX pending owner | Medium |
| Current URL and title subscriptions | none; stock NSH `web_view` `on_navigation_state_change` emits `WebNavigation` title and url | Spike 3 proved the existing navigation-state callback updates clue-card title and URL on Windows and Android (`results/3-result.md`), so no patch was needed for that path. A synchronous URL getter at switch time without an event is still not exposed: estimated +20 to +60 lines in nsh-platform-windows/src/native/web.rs | Event path verified by Spike 3; getter still estimated | Low |
| Extra browser arguments for CI fake media device | nsh-platform-windows/src/native/web.rs | 0005: +19 -1 | Done for CI only (STROPHE_WEBVIEW_EXTRA_ARGS) | Low |

Total patch size against pinned 02c8f4f: 8 files touched, 0001 to 0005 +623 -87 lines before rebases.

## Observations

Automated evidence: `.github/workflows/spike1-ci.yml` job `windows-spike1`, artifact `spike1-windows-report` with verdicts `fail-closed.json`, `phase1.json` and `restore.json` plus `webview2-version.txt`, and artifact `spike1-harness-windows-exe`. Fully green runs: 52233104577 (20m0s), 52236026742 (11m55s) and 52745715963 on `9a1de8f` (artifact exe uploaded). The harness "Default" slot is a third named profile (`S1_<run>_Default`) because the fork bans the engine Default profile name; the forced-failure phase checks that a request for `Default` creates no view. Popups use WebView2's own default popup window in the same profile; same-handler parity is an estimate in the patch table.

Owner Windows host rerun (30 December 2026): downloaded `spike1-harness-windows-exe` from run 52745715963 and ran fail-closed, first and restore against the local probe server on the owner ASUS VivoBook X515EA Windows 11 laptop with WebView2 Runtime 159.0.4402.78 (run `ownerwin1230174049`). All three verdicts PASS and `SPIKE1 VERDICTS PASS`: profile read-back names and distinct paths matched across kill and relaunch, fail-closed rejected `Default` with no view, all eight isolation rows passed, cookie names were A only, popup opened with 2 child reports, permission prompt A granted and B asked then denied, downloads A and B authorized with Default unauthorized, and `window.nsh` was undefined in all slots. This confirms the automated profile binding and isolation on the owner Windows machine; the manual day 5 rows below are still pending.

Leak-probe run ids: ciwin1228055723 (run 52233104577) and ciwin1228061232 (run 52236026742). Both ended with `probe_server_overall=PASS`, `positive_control=PASS`, `probe_errors=[]`.
Renderer crash and process kill results: process kill and relaunch tested in CI; CI kills phase 1 after the ready file, relaunches with the same run id and profile names, confirms profile paths and names match across restart, confirms persistent stores and downloads, and confirms sessionStorage is absent in the new view (per view). Renderer crash replacement remains pending owner manual.
Latency p50 / p95 / max per case (warm, cold, restart) and camera comparison: not measured; pending owner manual.
Any checklist regression or surprise: sessionStorage is per view, so it is present in A and B in phase 1 and expected absent after relaunch; `target=_blank` with rel=noopener starts with empty sessionStorage, so popup sharing grades persistent stores only. Host-control WebView2 COM calls must run on the UI thread of the view that created the controller; patch 0004 dispatches them from the engine thread (this fixed cookie names and memory target). Probe server now orders A-retains-after-B-set by event sequence rather than second-resolution timestamps. Owner input and latency checks are still unmeasured.

## Decision

Decision: GO / NO-GO / GO WITH CHANGES: automated isolation, fail-closed, popup sharing, permission prompt and patch table are PASS in CI; final decision remains pending until owner-manual input checklist, real-site sign-in, latency camera check and RAM soak are recorded below. Automated evidence supports GO for the isolation and fail-closed pass lines.

Exit taken if not GO (own host, or option E if the cause is NSH rather than the engine): none yet; automated evidence does not require an exit.

Surprises, and design doc sections to change: none required for the engine-level design yet; record that host-control COM calls across NSH's engine/UI threads need explicit UI-thread dispatch, and that popup sharing must exclude sessionStorage because it is per view. Same-handler popup parity needs either WebView2 SetNewWindow with an NSH-hosted view or acceptance of the default popup limits; design section 3.3 should keep that as a day 4 decision.

## Owner manual steps still pending

Status on 30 December 2026: the automated profile binding and isolation phases were rerun on the owner Windows 11 laptop and passed (WebView2 159.0.4402.78, run `ownerwin1230174049`). The measurements and hands-on checks below still need the owner; no local compile was run and no value is claimed where it was not measured. Camera availability: the owner has no 120 fps camera, so the camera film comparison cannot be performed; a 120 Hz display is not required by the plan (the timing instrument is a 120 fps or faster camera), and any instrumented latency numbers remain a separate measurement that cannot replace the film check.

Run these on the owner Windows machine (10 1809 or later with WebView2 Runtime), not in CI. Follow `docs/spike1-runbook.md` section 2 and `docs/Spike_plan.md` section 5. Never commit or log real origins, account names, cookie values or tokens.

1. Input checklist: on the patched NSH Windows build with a local test page, check typing, IME, touch, pen if available, drag and drop, shortcuts while the page has focus, dialogs over the page, file picker, downloads, fullscreen and display-scale change. Record pass or fail per item and any patch item that owns a regression.
2. Real-site sign-in: copy `spike.example.json` to `spike.local.json` (gitignored) and add Site-1 origin only locally. Sign in to Site-1 in profile A on Windows; confirm B and Default stay signed out; kill and relaunch; confirm A is still signed in. Record only the Site-N label.
3. Switch latency and camera check: use local pages with one solid color per profile, release build. Warm (view live) and cold (view not created) switches: 100 measured switches after one warm-up, report p50, p95 and max. Film 10 switches per case with a 120 fps or faster camera; if camera and instrumented numbers differ by more than a frame, camera wins. Pass: warm p95 at most 100 ms, cold at most 1 s.
4. RAM and soak: sample 1, 2, 4, 8, 16 live views, 30 s idle, 3 runs, median, plus marginal cost per view. Sum private bytes over the app process and WebView2 processes from GetProcessInfos. Run 30 minutes of random switching with harness-only LRU eviction; count evictions and renderer kills. Pass: no OS kill in the soak.
5. Lifecycle checks: renderer crash replacement (load chrome://crash, confirm rebuilt in same profile), TrySuspend on a hidden view, profile delete then restart verify, and forced profile read-back mismatch. Record results and update the patch table and Decision.
