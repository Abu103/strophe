# Strophe Android Compose prototype (Phases A to D)

Date: 1 January 2027  
Branch: `compose/prototype`  
Tested code commit: `a783cbb` (Phase D documentation commit follows)  
CI workflow: `.github/workflows/compose-ci.yml`  
Stack: AGP 8.7.3, Gradle 8.9, Kotlin 2.0.21, Compose BOM 2024.12.01, activity-compose 1.9.3, androidx.webkit 1.12.1, compileSdk 35, targetSdk 35, minSdk 29, JDK 17. No Rust, UniFFI, NSH, DI framework, database or custom theming.

## CI evidence

| Phase | Run | Result |
| --- | --- | --- |
| A: skeleton APK build and upload | https://github.com/Abu103/strophe/actions/runs/53131493830 | Success on `733fdc1` |
| B: initial green implementation | https://github.com/Abu103/strophe/actions/runs/53134742467 | Success on `48f4336` |
| B: deliberate-break red run (slot B bound to profile A) | https://github.com/Abu103/strophe/actions/runs/53135315629 | Failed in phase `first` with `FAILURES!!!`, 1 test, 1 failure |
| B: green after revert | https://github.com/Abu103/strophe/actions/runs/53135830593 | Success on `b64c1af` |
| C/D: Phase C behavior tests and final code | https://github.com/Abu103/strophe/actions/runs/53140041429 | Success on `a783cbb` |

The deliberate-break red run passed read-back and failed on leak assertions. Failed assertions were `store:A:scriptCookie`, `store:A:httpOnly`, `store:A:localStorage`, `store:A:indexedDB`, `store:A:cacheStorage`, `store:A:serviceWorker` (all `value_match=False`), `httpCache:A` (hits=0), `a_retains_after_b_set` (mismatch), `positive_control=FAIL`, and `overall=FAIL`. `sessionStorage` did not fail because it is per view. The revert restored `b64c1af` and passed both phases.

Final green run logs show phase `first` with `OK (1 test)` (32.849 s) and phase `restore` with `OK (1 test)` (14.328 s), after `am force-stop org.strophe.app` between them. The job also ran the forbidden-API and `WebView(` source checks successfully.

## What passed in CI (emulator only)

All tests are instrumented tests in `ProfileIsolationTest`, run as an API 36 `google_apis` x86_64 emulator with the probe server on localhost ports 8750 and 8751 and adb reverse.

- Only `ProfileWebViewFactory` constructs a WebView in `src/main`. CI source checks reject `CookieManager.getInstance`, `WebStorage.getInstance`, `ServiceWorkerController.getInstance`, `GeolocationPermissions.getInstance`, `addJavascriptInterface`, `addWebMessageListener`, `addDocumentStartJavaScript`, and any `WebView(` construction outside `ProfileWebViewFactory.kt`.
- Factory checks `WebViewFeature.MULTI_PROFILE`, rejects null, empty and `Default` profile names, binds with `WebViewCompat.setProfile` before other view setup, reads the profile name back, and destroys the view on mismatch or exception with no fallback.
- Forced read-back mismatch, `Default`, null and empty names produce no view.
- Slots A and B were created through the factory. The Default slot was a plain WebView created in test code only.
- Isolated stores passed for A and B with Default empty and A positive control passing: script cookie, HttpOnly cookie, localStorage, sessionStorage, IndexedDB, Cache Storage, service worker and HTTP cache (`a_retains_after_b_set` passed).
- Kill and restore passed across two instrumentation runs with the same run id: `first`, then `am force-stop org.strophe.app`, then `restore`. Cookie managers were flushed and views left the page before the kill. After relaunch, persistent stores survived in A and B, Default stayed empty, and sessionStorage was absent as expected for a new view.
- Popup profile passed: the popup child was created through the factory with the opener's profile (`A`), attached in the test host, and reported the opener's stores; server check `popup:A:window.open` passed.
- Permission prompt passed per profile and origin through a recording test handler: A was asked and granted, B was asked again and denied. The production path uses `ProfilePermissionStore` plus `AlertDialogProfilePermissionHandler`; geolocation prompts are denied and geolocation is disabled.
- Download cookie separation passed: A and B in-app fetches returned HTTP 200 with their own profile cookies; Default returned 401 and sent no cookies; server download records were authorized for A and B and unauthorized for Default.
- Cross-origin redirect cookie test passed: the first hop received the profile cookie, the redirect to a different origin received no Cookie header, and the final response was HTTP 200.
- Queued delete across restart passed: a temporary profile loaded in the `first` process was queued for deletion; the next process startup (`MainActivity.onCreate` before any WebView exists) drained the queue, and the profile was gone from `ProfileStore`.
- `INTERNET`, `CAMERA`, `RECORD_AUDIO` and `MODIFY_AUDIO_SETTINGS` are in the manifest; `allowBackup=false`. Main manifest disables cleartext; debug-only network security config permits cleartext only for `localhost` and `127.0.0.1`.
- The debug APK built and uploaded; both debug and androidTest APKs installed on the emulator.
- Compose UI code exists for create, rename, delete, switch in a bottom sheet, identity strip (color, monogram, label), one visible view per profile, and a URL field with Back, Reload and Go. `MainActivity` starts in each test phase, and the profile list sits behind the `ProfileList` interface.

## What was not tested

- A03 results are intentionally empty. Emulator results do not count as A03 results.
- Renderer death (`onRenderProcessGone`) rebuild is implemented but not exercised by a test.
- Compose UI interactions (create, rename, delete, switch sheet, URL field, Back, Reload, Go, popup dialog) were not exercised by an automated UI test or manually on the emulator.
- The production `AlertDialogProfilePermissionHandler` dialog path was not exercised manually; tests use the recording handler and adb-granted OS permissions.
- Real websites and real sign-in flows were not tested; all pages were localhost probe pages.
- Release build, signing, release cleartext policy, and ABI install checks on non-emulator devices were not tested. Only the debug APK artifact was built.
- Latency, RAM, soak, lifecycle and real-device behavior were not measured; these belong to later work.

## A03 rows (left empty for the owner)

Device: Samsung Galaxy A03, Android 13, arm64 (not run in this phase).

| Check | Result | Notes |
| --- | --- | --- |
| Install debug APK on A03 |  |  |
| Launch app and create/rename/delete/switch profiles |  |  |
| URL field, Back, Reload on a local page |  |  |
| Profile isolation on device (A/B/Default) |  |  |
| Popup opens in same profile |  |  |
| Camera/microphone asked again in B |  |  |
| Download cookie separation |  |  |
| Queued delete after restart |  |  |
| Real-site sign-in by hand |  |  |

## APK size

- File: `compose-prototype-debug-apk` artifact, `app-debug.apk`
- APK size: 22,568,933 bytes (21.52 MiB)
- Artifact zip size reported by GitHub: 7,792,157 bytes
- SHA-256: `261639A537B3960B6DFA72E66A43D5FD68DCD7FD6D36AB9E0209551014B6FB76`
- Build: debug, debuggable, not release-signed

## Go / no-go for dropping the Android fork

**Conditional GO, pending the A03 rows.** The plain Kotlin + Jetpack Compose prototype with androidx.webkit profiles and no Rust, NSH or fork passed the Phase B isolation/fail-closed/kill-restore tests and the Phase C popup, per-profile permission, download cookie and queued-delete tests on the API 36 emulator, with the deliberate-break run proving the leak assertions fail closed. This evidence supports dropping the NSH Android fork and the Android patch set. Do not delete the fork until the owner fills the A03 rows above and they pass on the Galaxy A03; until then keep the fork as the fallback and treat the A03 gate as open.
