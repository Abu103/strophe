# Spike 2 result: Android

Date: 30 December 2026
Harness commit: 28d749b400712f641e0cb7185034988dfd8b9695 (adds the ram-hold phase; CI run 52765907023 success; phase verdicts measured on CI run 52752438723 on 89bdacd; initial run 52259741048 on e28859c)
NSH commit (expected pinned v0.11.0, commit 02c8f4f, plus patch commits): 02c8f4fbae450c705340178e1ce34e49a44961c8 (tag v0.11.0) plus patches/nsh-v0.11.0/0001 to 0010, applied in CI by tools/setup-nsh.sh
Engine versions (Android WebView version and provider package): Android WebView 133.0.6943.137, provider package com.google.android.webview (API 36 google_apis emulator)
Device class: GitHub hosted ubuntu-latest runner with KVM and an API 36 google_apis x86_64 emulator, not the owner phone

## Device facts

| Fact | Value |
| --- | --- |
| Device model or emulator image | Emulator sdk_gphone64_x86_64 (emu64xa), image system-images;android-36;google_apis;x86_64 |
| Android version and API level | Android 16, API 36 |
| ABI (32-bit or 64-bit) | x86_64 (64-bit) |
| RAM | 2,532,300 kB MemTotal reported by /proc/meminfo on the emulator (configured 2560 MB) |
| WebView version and provider package | 133.0.6943.137, com.google.android.webview |
| MULTI_PROFILE supported at runtime (yes / no) | yes (WebViewFeature.MULTI_PROFILE true) |
| Multi-process WebView state | WebViewCompat.isMultiProcessEnabled true; MULTI_PROFILE requires multi-process mode |
| Concurrent profiles tested (yes / no) | yes, on the emulator and on the owner Samsung A03 (named profiles A and B plus the engine Default profile in one app process) |
| If MULTI_PROFILE is absent: steps 2, 7 and 8 only and note concurrent profiles untested | not triggered; MULTI_PROFILE and multi-process are true at runtime on the emulator and the Samsung A03 |

## Owner phone facts (30 December 2026)

The Samsung A03 was attached over Wi-Fi adb (`android:192.168.1.2:5555`) for the owner-manual Spike 2 runs.

| Fact | Value |
| --- | --- |
| Device model | Samsung SM-A035F (a03), Android 13, API 33, arm64-v8a |
| RAM | MemTotal 2,608,792 kB from `/proc/meminfo` |
| WebView | Android WebView 159.0.8154.107, provider package com.google.android.webview |
| MULTI_PROFILE supported at runtime | yes; multi-process enabled true; `WebViewCompat.isMultiProcessEnabled()` path exercised by the harness |
| Display | 720 x 1600 at 60 Hz (built-in; the Spike 3 hidden-display runs used phonedriver's 1600 x 720 hidden virtual display at 60 Hz per the owner's request) |
| Harness APK | `spike2-harness-android-apk` from CI run 52752438723 (phases) and run 52765907023 (ram-hold), installed by `adb install`, then uninstalled after the proof |

## Automated evidence

- Workflow: `.github/workflows/spike2-ci.yml`, job `android-spike2`, latest run 52752438723 on `89bdacd`, conclusion success: https://github.com/Abu103/strophe/actions/runs/52752438723 (initial run 52259741048 on `e28859c`).
- Run id: `ciandroid1798634820`. Machine-readable verdicts in artifact `spike2-android-report`: `fail-closed.json` PASS, `phase1.json` PASS, `restore.json` PASS, `queued-delete-queue.json` PASS, `queued-delete-apply.json` PASS, `restart-suffix-late.json` PASS, `restart-suffix-configure.json` PASS, `restart-suffix-set.json` PASS, `restart-suffix-probe-present.json` PASS and `restart-suffix-probe-absent.json` PASS, plus `device-facts.txt`, `harness-logcat.txt`, `logcat.txt`, `probe-server.log`, `webviewupdate.txt`, `meminfo.txt`. Earlier run 52259741048 verdicts `fail-closed.json`, `phase1.json` and `restore.json` were PASS for run id `ciandroid1798447926`.
- CI also materializes `vendor/nsh` from the pinned tarball, applies patches 0001 to 0010, and compiles the patched NSH Android Java runtime (`WebBox.java`, `WebDownloads.java`, `Mounter.java`, `ProfileBinding.java`, `ProfilePermissions.java`, `AppActivity.java`) with `androidx.webkit:webkit:1.12.1` inside the Gradle harness APK. The workflow fails closed on patch failure, missing patched symbols (including `prepareProcess`, `setDataDirectorySuffix` and `queueProfileDelete`), bridge presence, build failure, profile read-back mismatch, any probe error, missing verdict, or any failed verdict check.
- Harness slots: A binds named profile `S2_<run>_A`, B binds `S2_<run>_B`; the harness-only Default slot opens the actual engine Default profile (`read_back=Default`) as a plain WebView and product `ProfileBinding` rejects that name. The harness drives localhost probe-server endpoints automatically and captures profile cookie managers, permission callbacks, popup views and downloads.
- Latest run 52752438723 on `89bdacd` keeps the original fail-closed, first and restore phases green and adds the queued-delete and restart-suffix phases below. Spike 0 (`spike-ci` run 52751767581 on `d675103`), Spike 1 (`spike1-ci` run 52752438647 on `89bdacd`), Spike 3 and Spike 4 also run the same patch set (0001 to 0010) through their own builds.
- Real Samsung A03 run on 30 December 2026 (`run_id=phone1798638410`): all ten verdict files PASS on Android 13 / API 33, arm64-v8a, WebView 159.0.8154.107. `phase1.json` and `restore.json` report MULTI_PROFILE true, multi-process true, read-back `S2_phone1798638410_A`, `S2_phone1798638410_B` and `Default`, ProfileStore listing all three, all eight isolation rows PASS, bridge undefined, permission prompt A granted and B asked then denied, popup sharing PASS, download auth PASS (A and B authorized, Default unauthorized). Queued-delete-queue/apply PASS (deleted profile absent from ProfileStore after restart). Restart-suffix-late PASS (late call rejected after WebView creation), configure/set/present/absent PASS with suffix `a1798638410` retaining cookie and localStorage and suffix `b1798638410` seeing neither. The run used the probe server over `adb reverse` on ports 8750 and 8751; local outputs are kept outside the repo. Test apps were uninstalled after the proof.

## Pass table

| Pass line | Target | Measured | Met |
| --- | --- | --- | --- |
| Isolation proof per storage type (design section 3) | every row isolated with positive control in A | Script cookie, HttpOnly cookie, localStorage, sessionStorage, IndexedDB, Cache Storage, service worker and HTTP cache all PASS in the server verdict for A, B and Default; A positive control PASS; A still holds A's value after B is set; B refuses A's values; Default empty in every probe; sessionStorage present in A and B before kill and absent after relaunch (per view); all eight also PASS after kill + relaunch with the same run id. Verdicts fail-closed.json, phase1.json and restore.json PASS in run 52259741048 | Yes (automated localhost probes on emulator) |
| Binding fails closed | forced failure creates no view | Fail-closed phase: `Default` name rejected with no view, empty name rejected, null name rejected, forced read-back mismatch rejected and the view destroyed with no view returned; valid binding read-back matches and ProfileStore lists the profile. Every view bind in first/restore verifies read-back before first load. fail-closed.json PASS | Yes (automated) |
| Warm switch latency | p95 at most 150 ms over 100 switches after one warm-up; camera check recorded | not measured in CI | Pending owner manual |
| Cold switch latency | p95 at most 2.5 s over 100 switches after one warm-up; camera check recorded | not measured in CI | Pending owner manual |
| Restart switch latency | p95 at most 4 s | not measured in CI | Pending owner manual |
| Soak | 30 minutes random switching; app never killed; evictions and renderer kills counted | not measured in CI | Pending owner manual |
| Downloads | profile cookie jar; works | A and B downloads authorized using each profile's own cookie manager; Default unauthorized with no login cookie sent; server download checks PASS. DownloadListener is wired and direct profile-cookie fetch drives the existing `/download` endpoint for all slots | Yes (automated localhost probes) |
| Permissions | prompt per profile and origin; asked again in B | Slot A prompt for VIDEO_CAPTURE and AUDIO_CAPTURE granted and `getUserMedia` outcome granted; slot B prompt observed again, denied, outcome denied; ProfilePermissions store prototype compiled in the fork. NSH WebBox dialog path not run inside a packaged app | Yes for harness prompt path; NSH dialog path pending owner manual |
| Renderer crash replacement | view rebuilds in the same profile | WebBox.revive now calls bindWeb(profileName) so a rebuilt view binds the same profile; compiled in CI; runtime chrome://crash reload not run | Pending owner manual |
| Fullscreen | still works | Stock NSH `WebBox` (`enterFullScreen`/`endFullScreen`) and `Mounter` (`webFullScreen`/`leaveWebFullScreen`) fullscreen paths compile with patches 0006 to 0009; runtime fullscreen check not run | Pending owner manual |
| Input checklist | typing, IME, touch, pen if available, drag and drop, shortcuts, dialogs, file picker, downloads, fullscreen, display-scale change | not measured in CI | Pending owner manual |
| Engine-level proof | view profile name matches expectation and ProfileStore lists both | Slot A, B and Default read-back names match expected `S2_<run>_A`, `S2_<run>_B` and `Default`; ProfileStore lists `Default`, `S2_<run>_A`, `S2_<run>_B`; same names after kill and relaunch; multi-process enabled; `typeof window.nsh` is undefined in A, B and Default; popup child binds the opener profile; verified in phase1.json and restore.json on the emulator and the Samsung A03 | Yes (automated) |
| Queued profile delete | delete a profile that was in use queued, then gone after restart before any WebView | `queued-delete-queue.json`: bound profile `S2_<run>_Queued` read back, wrote cookie and localStorage, view destroyed, then `ProfileBinding.queueProfileDelete` persisted the pending delete; profile still listed before restart. After `am force-stop`, `queued-delete-apply.json`: `ProfileBinding.prepareProcess` drained the queue before any WebView; `lastProcessedDeletes` contains the name, ProfileStore lists only `Default`, A and B, pending queue empty; PASS on emulator run 52752438723 and Samsung A03 run `phone1798638410` | Yes (automated on emulator and real phone) |
| Restart-mode data directory suffix | suffix set before any WebView use; each suffix has its own storage | `restart-suffix-late.json`: creating a WebView first then calling `applyDataDirectorySuffix` is rejected with `IllegalStateException: Can't set data directory suffix: WebView already initialized` and PASS. `restart-suffix-configure` stores suffix `a<stamp>`; `restart-suffix-set` applies it at process start and writes cookie plus localStorage; new process probe with suffix `a<stamp>` finds both present; next process with suffix `b<stamp>` finds both absent; PASS on emulator run 52752438723 and Samsung A03 run `phone1798638410` | Yes (automated on emulator and real phone) |
| Live-view RAM curve | 1, 2, 4, 8, 16 live views, 30 s idle, 3 runs, median, plus marginal cost per view | Samsung A03 run `ram1798639931` using the `ram-hold` phase (CI run 52765907023) summed app PSS plus every new WebView sandboxed renderer process from `ps -A` comparison: total medians 227.35, 258.24, 284.80, 339.23, 453.76 MB; all 15 runs kept the app alive; lmkd reclaimed background apps at higher counts but never `org.strophe.spike2` | Yes (measured on real phone; table below) |

Additional automated checks from phase 1 and restore:

- Popup sharing: `window.open` opened a child WebView bound to A's profile; child report inherited opener script cookie, localStorage, IndexedDB and Cache Storage; popup profile read-back matched A; server popup checks PASS.
- Bridge removal: `/bridge` reports `typeof window.nsh == "undefined"` in A, B and Default (server observation checks and harness bridge summary PASS).
- Cookie names: profile cookie managers showed script cookie only in A before B was set (A had probe_http, probe_login, probe_script; B and Default had none), and A/B/Default downloads confirmed cookie separation.
- Restore: CI killed the app with `am force-stop`, verified relaunch, re-probed A, B and Default with the same run id; all persistent stores and cookies survived; sessionStorage absent in the new views; profiles read back unchanged.
- Queued delete: the queued profile name was not present in `profile_store_names` after restart, which listed only `Default`, A and B; delete was processed before any WebView existed.
- Restart suffix: `setDataDirectorySuffix` failed closed when called after WebView creation; suffix `a<stamp>` survived a force-stop with cookie and localStorage present, and suffix `b<stamp>` saw neither; the stored suffix was cleared at the end.

## Patch table

Patches are in `patches/nsh-v0.11.0/` and are applied by `tools/setup-nsh.sh` after 0001 to 0005. Lines are counted against pinned 02c8f4f after 0001 to 0005.

| Item | Files | Lines | Done or estimated | Rebase risk |
| --- | --- | --- | --- | --- |
| Pass profileName prop from Rust Android encode to Mounter/WebBox; bind at first WebView creation and revive, validate name, reject engine Default and empty/null, read back before use, destroy view and emit error on failure | `crates/nsh-platform-android/src/encode.rs`, `crates/nsh-platform-android/java/com/longbridge/nsh/Mounter.java`, `crates/nsh-platform-android/java/com/longbridge/nsh/WebBox.java`, `crates/nsh-platform-android/java/com/longbridge/nsh/ProfileBinding.java` (new) | 0006: +295 -45 (4 files; ProfileBinding +205) | Done; compiled in CI with androidx.webkit, exercised by fail-closed/first/restore probes | Medium (WebBox lifecycle and configure signature) |
| Use bound profile's cookie manager for downloads and expose profile service worker, web storage and geolocation objects | `WebBox.java`, `WebDownloads.java`, `ProfileBinding.java` helpers | 0008: +15 -1; helpers included in 0006 (+~25) | Cookie manager done and download auth PASS in harness. Audit of NSH Android Java after patch 0008 finds `WebDownloads.open` as the only global `CookieManager.getInstance()` call; there are no `WebStorage.getInstance()`, `ServiceWorkerController.getInstance()` or `GeolocationPermissions.getInstance()` call sites in NSH Java to switch. `ProfileBinding` exposes the bound profile's service worker controller, geolocation permissions and web storage helpers for future product use. Probe matrix covers service worker and web storage isolation; geolocation-specific prompt runtime path remains untested | Low |
| Remove page bridge (`window.nsh` and `addJavascriptInterface`) | `WebBox.java` | 0007: +2 -14 | Done; runtime probe undefined in all slots | Low |
| Permission prompt per profile and origin for camera and microphone | `WebBox.java`, `ProfilePermissions.java` (new) | 0009: +97 -4 | Prototype done and compiled; harness WebChromeClient prompt path proves A granted and B asked then denied; NSH WebBox dialog runtime path pending owner manual | Medium |
| Rebuilt WebView after renderer crash on same profile | `WebBox.java` (`revive` uses `bindWeb(profileName)`) | included in 0006 | Implemented and compiled; runtime crash probe pending owner manual | Medium |
| Popups in same bound profile | harness-only popup binding through ProfileBinding; no NSH `WebBox.onCreateWindow` patch added because Spike 0 showed Site-1 needs no popup | 0 in fork | Harness popup sharing proof PASS; NSH popup patch not added | Low |
| Queued profile delete and restart-mode data directory suffix | `AppActivity.java`, `ProfileBinding.java` | 0010: +210 -0 (2 files) | Done; compiled in CI, exercised by queued-delete and restart-suffix phases | Low |

Total Android patch size against pinned 02c8f4f after 0001 to 0005: 7 files touched, +619 -64 lines across patches 0006 to 0010 (`WebBox.java`, `Mounter.java`, `WebDownloads.java`, `encode.rs`, new `ProfileBinding.java`, new `ProfilePermissions.java`, `AppActivity.java`). Patches 0006 to 0009 alone are 6 files, +409 -64 lines.

Day 1 gate note: the patched Android Java runtime compiles with androidx.webkit and runs on the emulator in the Gradle harness APK. The full Rust core plus patched Android Java runtime `nsh package` APK gate is now covered by Spike 4: `harness-spike4/tools/build-android-runtime.sh` builds the fork's Android runtime classes with patches 0001 to 0010 and androidx.webkit 1.12.1, `spike4-ci` packages the Spike 4 APK with that runtime and passes fail-closed, read-back and isolation verdicts on the emulator, and `spike3-ci` builds the Spike 3 harness and twin APKs with the same runtime. Real-phone execution remains owner manual.

## RAM curve

Measured on the Samsung A03 (SM-A035F, Android 13 / API 33, MemTotal 2,608,792 kB) with CI artifact run 52765907023 (`ram-hold` phase). Each run launched the stated number of live bound profiles, waited 30 s idle, then summed `dumpsys meminfo` TOTAL PSS of `org.strophe.spike2` plus every new WebView sandboxed renderer PID found by comparing `ps -A -o PID,NAME` before and after launch. Renderer process counts were 1, 3, 5, 9 and 17 at 1, 2, 4, 8 and 16 views. All 15 runs kept the app alive; lmkd reclaimed background apps (for example `com.samsung.android.app.clockface`) at higher counts but never `org.strophe.spike2`.

| Live views (1, 2, 4, 8, 16) | Run 1 PSS | Run 2 PSS | Run 3 PSS | Median | Marginal cost per view |
| --- | --- | --- | --- | --- | --- |
| 1 | 233.26 MB | 227.20 MB | 227.35 MB | 227.35 MB | baseline |
| 2 | 262.49 MB | 257.64 MB | 258.24 MB | 258.24 MB | +30.89 MB for the extra view (renderer process count 1 to 3) |
| 4 | 286.58 MB | 284.57 MB | 284.80 MB | 284.80 MB | +13.28 MB/view (2 to 4) |
| 8 | 339.23 MB | 337.54 MB | 348.50 MB | 339.23 MB | +13.61 MB/view (4 to 8) |
| 16 | 453.76 MB | 461.21 MB | 426.74 MB | 453.76 MB | +14.32 MB/view (8 to 16); +15.09 MB/view overall (1 to 16) |

## Observations

Leak-probe run id: `ciandroid1798634820` (latest run 52752438723); earlier `ciandroid1798447926` (run 52259741048); real phone run id `phone1798638410`. All verdict JSON files PASS; probe server overall PASS and positive control PASS in first and restore; no probe errors.
Real Samsung A03 results: all ten verdict JSON files PASS; engine read-back matched `S2_phone1798638410_A`, `S2_phone1798638410_B` and `Default`; ProfileStore listed all three after first and restore; `typeof window.nsh` undefined; permission prompt A granted and B asked then denied; popup sharing and download cookie separation PASS; queued delete and restart suffix PASS. The A03 WebView is 159.0.8154.107 on API 33, newer than the emulator WebView 133, so the same fail-closed and isolation behavior holds across both provider versions.
Renderer crash and process kill results: process kill and cold relaunch tested in CI and on the Samsung A03; A and B cookies and all persistent stores survived; sessionStorage absent in the new views; profile names and ProfileStore listing unchanged after restart. Renderer crash replacement is implemented in the revive path but not executed in CI or on the phone.
Queued delete and restart-mode suffix results: queued delete drained at process start before any WebView and ProfileStore no longer listed the deleted profile; restart suffix applied before any WebView, rejected after WebView initialization, preserved cookie and localStorage under the same suffix across force-stop, and saw neither under a different suffix.
Soak eviction and renderer kill count; low-memory killer logcat hits: not measured in CI; real-phone 30-minute random-switch soak remains owner manual. The shorter 30 s idle live-view RAM curve on the A03 is recorded above, and no run lost the app process.
Any surprise: Android WebView audio capture needs `MODIFY_AUDIO_SETTINGS` in the manifest in addition to `CAMERA` and `RECORD_AUDIO`; without it `getUserMedia` reports NotReadableError even when the WebChromeClient grants the page. ProfileStore and profile read-back calls must run on the UI thread. Cookies and Cache Storage need a flush and a page leave before a force-stop to persist reliably. The API 36 google_apis image carries WebView 133 (API 35 image carried WebView 124); ProfileStore returns the expected list on UI thread on both. On the Samsung A03 the WebView is 159.0.8154.107, `ProfileStore.deleteProfile` returned true and removed the queued profile at the next process start, and a late `setDataDirectorySuffix` after WebView creation threw as expected. Debug APKs from different CI runs use different debug keys, so an `adb install -r` over a previous harness build fails with `INSTALL_FAILED_UPDATE_INCOMPATIBLE`; uninstall before installing a newer build.

## Decision

Decision: GO / NO-GO / GO WITH CHANGES: automated Android isolation, fail-closed binding, profile read-back, downloads cookie separation, permission prompt, popup sharing, bridge removal, process-kill restore, queued profile delete and restart-mode data directory suffix are PASS in CI on the API 36 emulator with the patched NSH Android Java runtime. Automated evidence supports GO for the isolation and fail-closed pass lines. Final decision remains pending the owner-manual real-phone items below.

Exit taken if not GO (raise minimum spec, ship restart mode, or option E): none yet; automated evidence does not require an exit.

Surprises, and design doc sections to change: design section 3.3 should note the Android WebView `MODIFY_AUDIO_SETTINGS` manifest requirement for camera/microphone prompts, the UI-thread requirement for ProfileStore/profile read-back, that `WebView.setDataDirectorySuffix` fails closed after WebView initialization, that profile data needs CookieManager.flush plus leaving the page before an OS kill, and that queued profile deletes drain in `AppActivity.onCreate` before any WebView loads. The engine Default profile read-back is `Default`; product ProfileBinding rejects it and the harness-only Default slot is the only path to it.

## Owner manual steps still pending

Status on 30 December 2026: the Samsung A03 was attached over Wi-Fi adb (`android:192.168.1.2:5555`, SM-A035F, Android 13 API 33, WebView 159.0.8154.107). Completed on the real phone: all Spike 2 fail-closed/first/restore/queued-delete/restart-suffix phases PASS, the 1/2/4/8/16 live-view RAM curve, and the Spike 4 packaged APK proof (see `results/3-result.md`). Test apps were uninstalled after the proof. Remaining real-phone rows are the 30-minute random-switch soak, instrumented switch latency (camera comparison unavailable: the owner has no 120 fps camera, and a 120 Hz display is not required), real-site sign-in by hand, renderer crash replacement, fullscreen, queued delete and restart-mode on a non-MULTI_PROFILE device, and the real input checklist; no value is claimed for those. The full patched Android runtime `nsh package` gate and the RAM curve are no longer pending.

Run these on the real low-end phone over adb, not in CI. Follow `docs/Spike_plan.md` section 5 (Spike 2) and never commit or log real origins, account names, tokens or cookie values. Use the CI artifact `spike2-harness-android-apk` (`app-debug.apk`) and `adb reverse tcp:8750 tcp:8750` / `tcp:8751 tcp:8751` with `probe-server/probe_server.py` running on the host.

1. Real low-end phone soak: install the debug harness on the phone, confirm `MULTI_PROFILE=true` from the fail-closed/first verdict engine block, then run 30 minutes of random profile switching with harness-only least-recently-used eviction. Count evictions and renderer kills; watch `adb logcat` for the low-memory killer. Pass: the app is never killed in the soak. Pending manual; the harness has no random-switch eviction loop yet.
2. RAM curve on the real device: completed on the A03; results are in the RAM curve table above.
3. Switch latency and camera measurement: use local pages with one solid color per profile, release build. Measure warm (view live), cold (view not created) and restart switches separately: 100 switches per case after one warm-up, instrumented end at `postVisualStateCallback` then the next Choreographer frame; report p50, p95 and max. Film 10 switches per case with a 120 fps or faster camera; if camera and instrumented numbers differ by more than a frame, camera wins. Pass lines: warm p95 at most 150 ms, cold p95 at most 2.5 s, restart p95 at most 4 s. Pending; the owner has no camera so the 120 fps film check cannot be performed (a 120 Hz display is not required), and the harness has no switch-latency phase.
4. Real-site sign-in: copy `spike.example.json` to `spike.local.json` locally (gitignored), push it to the phone's app-private files directory with `adb push` and `run-as`, sign in to Site-1 by hand in profile A, confirm B and Default stay signed out, kill and relaunch with `adb shell am force-stop org.strophe.spike2`, and confirm A is still signed in. Record only the Site-N label and cookie names in `spike.local.json`, never in results or logs. Pending manual sign-in; Spike 0 already recorded Site-1 sign-in and relaunch persistence on the A03.
5. Concurrent profiles on the A03 or Vivo phone: completed on the Samsung A03 with all ten verdicts PASS and simultaneous A/B/Default views, MULTI_PROFILE true, multi-process true, read-back matching and ProfileStore listing all three; the Vivo was not used.
6. Additional lifecycle manual checks before final decision: renderer crash replacement with `chrome://crash` (view rebuilds in the same profile), fullscreen, queued delete and restart-mode on a non-MULTI_PROFILE device, and the real input checklist. Queued delete and restart-mode suffix logic are automated on the emulator and PASS on the A03 (which supports MULTI_PROFILE); the non-MULTI_PROFILE hardware case and the visual/input checks remain manual.
