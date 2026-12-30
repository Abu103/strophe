# Spike 3 result: MD3 and runtime tokens

Date: 28 December 2026
Harness commit: 87dffcf46110626023c61a7a970f6359c372a46d (CI run 52331419256, Windows and Android jobs both success; documentation commit follows)
NSH commit (expected pinned v0.11.0, commit 02c8f4f, plus patch commits): 02c8f4fbae450c705340178e1ce34e49a44961c8 (tag v0.11.0) plus patches/nsh-v0.11.0/0001 to 0009 applied in CI by tools/setup-nsh.sh. The Spike 3 Android build strips the Android encode.rs profileName field added by patch 0006 so the Rust core matches the prebuilt v0.11.0 Android runtime classes.dex (see Observations).
Engine versions (Windows WebView2 Runtime, Android WebView and provider package): Windows WebView2 Runtime on the windows-2025 runner (runner image Edge/WebView2 build 159.0.4402.55; NSH does not log a separate runtime version); Android WebView 133.0.6943.137, provider package com.google.android.webview.
Device class (Windows machine; real low-end phone or emulator): Windows Server 2025 GitHub-hosted runner (private-repo runner class, 64 Hz virtual display, software rendering); Android 16 / API 36 google_apis x86_64 emulator (sdk_gphone64_x86_64, 540 x 960 at 240 dpi, 2560 MB RAM) with KVM on ubuntu-latest. Neither is the owner phone.
Color utility pinned version: @material/material-color-utilities 0.4.0, commit eeaf82b8e11bf20f6d8da7c76336575b69e79e01, npm tarball sha256 2f0b759749846357dd2d9ce0e1d5e8071e5b51bda24178b3d24ba75afa7f723d. Scheme TonalSpot, 2021 spec, contrast level 0. Rust crate md3 matches the five official reference seeds in md3/tests/reference_vectors.json; cargo test --manifest-path md3/Cargo.toml passes 7 tests on both Windows and Linux CI.
TSX interface can call the Rust core (yes / no / not attempted): yes. The TSX twin imports `Md3` from `strophe/md3`, calls `Md3.themeJson("#6750A4")`, applies it with `setTheme(JSON.parse(themeJson))`, and calls `Md3.markReady` on the first animation frame. Both platforms log `SPIKE3_TWIN_READY ... primary=#65558f theme_json_bytes=4854 tsx_called_rust=true`.

## Automated evidence

- Workflow: `.github/workflows/spike3-ci.yml`, run 52331419256, conclusion success: https://github.com/Abu103/strophe/actions/runs/52331419256
- Windows job: Windows Server 2025 runner, artifact `spike3-windows-report` (id 18068082694): `windows-functional.json` PASS, `windows-verdict-a.json`, `windows-harness/app.log`, `retheme.json`, `clue.json`, `spike3-evidence.json`.
- Android job: API 36 emulator runner, artifact `spike3-android-report` (id 18066823088): `android-functional.json` PASS, `android-verdict-a.json`, `android-harness/logcat.txt`, `device-facts.txt`, `android-harness/webviewupdate.txt`.
- Automated checks cover functional retheme, frame phases, clue cards, the packaged Rust/TSX twin apps and Verdict A measurements. No real site, account, secret or real origin is used; the clue pages are served by the harness's local loopback server.

## Pass table

| Pass line | Target | Measured | Met |
| --- | --- | --- | --- |
| Token port | MD3 and shadcn token names correct on both platforms | md3 tests 7 passed on Windows and Android CI; TonalSpot light/dark roles match official vectors for #6750A4, #006A6A, #B3261E, #FFD600 and #000000; readback contains MD3 roles (`primary-container` #e9ddff/#4d3d75, `surface-container-high` #ece6ee/#2b292f, `outline-variant` #cac4cf/#49454e) and shadcn names (`background`, `foreground`, `destructive`, `ring`, `sidebar-ring`, `chart-5`) on both platforms | Yes |
| Runtime retheme | seed changed from Rust while running; rethemes without restart | Windows and Android both changed initial seed #6750A4 to #006A6A in the same process: primary light #65558f -> #006a6a, primary dark #cfbdfe -> #80d5d4, background #fdf7ff -> #f4fbfa, same_process true, no_restart true, MD3 and shadcn tokens present. Path: `nsh_base::Theme::from_json` -> `nsh_core::element::set_tokens` -> `nsh_base::theme()` | Yes |
| Frame time | 10,000 synthetic profiles: 95% of frames within one refresh interval while scrolling and searching | NSH `nsh::fps` rolling 120-frame window at the end of each phase: Windows (64 Hz, 15.62 ms) rail over 2%, sheet over 1%, palette over 1%; Android (60 Hz, 16.67 ms) rail over 2%, sheet over 4%, palette over 4%. No phase exceeds 5% over budget | Yes (automated on hosted runner and emulator) |
| Clue cards | engine title and URL changes feed clue cards | `web_view` loaded local /alpha then /beta; title updated from "Clue Alpha Page" to "Clue Beta Page" and URL to `http://127.0.0.1:<ephemeral>/beta`; four navigation-state events and no webview errors on both platforms | Yes |
| Ready bottom sheet | checked during this spike and recorded | NSH v0.11.0 already ships a bottom sheet: `crates/nsh-base/src/sheet.rs` (`Sheet`, overlays part). The harness and both twins use it for the 10,000-profile sheet; recorded in SPIKE3_START, retheme.json and spike3-evidence.json on both platforms | Yes |
| Shell verdict A | Rust shell kept, or twin built and verdict A measured against the proposed line | Rust and TSX twins (10,000-profile rail plus bottom sheet, no web view) were built and measured on Windows and the Android emulator; TSX called the Rust MD3 core on both. Windows meets both Verdict A lines; Android meets cold start and misses idle memory (+8.24 MB, +23.66%). Overall proposed line not met on Android; pure Rust shell kept | Yes (measured; line met on Windows, idle line missed on Android) |

## Rust and TSX table

| Measure | Method | Rust shell | TSX shell | Delta | Proposed line met (yes / no) |
| --- | --- | --- | --- | --- | --- |
| Cold start to first shell frame, Windows | Process killed each time; spawn to first animation-frame ready file; median of 20 | 152.52 ms (range 131.20 to 231.51) | 153.09 ms (range 131.48 to 182.22) | +0.57 ms (+0.37%) | Yes: at most +10% and at most +150 ms |
| Idle memory, Windows | Private bytes 30 s after start; median of 5 | 16.24 MB (range 15.87 to 16.52) | 15.93 MB (range 15.49 to 16.08) | -0.31 MB (-1.91%) | Yes: at most +10% and at most +15 MB |
| Cold start to first shell frame, Android | `am force-stop` then `am start -W` TotalTime; median of 20 | 2112 ms (range 1603 to 4291) | 852 ms (range 756 to 1171) | -1260 ms (-59.66%) | Yes: at most +10% and at most +150 ms (TSX lower, see Observations) |
| Idle memory, Android | `dumpsys meminfo` TOTAL PSS 30 s after start; median of 5 | 34.83 MB (range 26.23 to 35.31) | 43.07 MB (range 42.68 to 44.32) | +8.24 MB (+23.66%) | No: +23.66% exceeds +10% (absolute +8.24 MB is under +15 MB) |

Combined Verdict A: Windows meets both lines; Android meets cold start but misses idle memory. TSX can call the Rust core on both platforms (`tsx_called_rust=true`). The proposed line for a hybrid TSX shell is therefore not met across both platforms.

## Observations

Frame time p50 / p95 / max and refresh interval:
- Windows 64 Hz (15.62 ms refresh): rail frame p50/p95/max 1.53 / 33.12 / 47.80 ms, over 2% (early cold window max 7%); sheet 1.83 / 5.24 / 113.26 ms, over 1%; palette 1.74 / 4.54 / 17.33 ms, over 1%. Median shown-frame gap 33.26 / 33.76 / 39.54 ms (about 25 to 27 fps, hosted VM virtual display).
- Android 60 Hz (16.67 ms refresh): rail frame p50/p95/max 0.32 / 7.57 / 30.45 ms, over 2%; sheet 0.36 / 15.82 / 87.82 ms, over 4%; palette 0.37 / 12.79 / 49.54 ms, over 4%. Median shown-frame gap 23.35 / 27.09 / 26.99 ms (about 30 fps on the software-rendered emulator).
- Pass/fail uses NSH's own `over` percentage (the share of shown frames whose main-thread frame work exceeds one refresh budget) in the last rolling 120-frame window of each phase. Early cold frames before the phase window can show higher transient `over` values (Windows rail max 7%), recorded in the artifact JSON.
Bottom sheet finding: a ready bottom sheet exists in pinned NSH v0.11.0 (`crates/nsh-base/src/sheet.rs`, `Sheet` and overlays); it opens, runs a 10,000-profile list and closes on Windows and Android, so no custom sheet is needed for the shell design.
Any surprise:
- The fork's Android Java profile binding patches (WebBox, Mounter, ProfileBinding) are not in the packaged APK produced by the prebuilt NSH v0.11.0 CLI: `nsh package --target android` uses the release's prebuilt `classes.dex`, which has no profileName handling. The fork's `encode.rs` profileName field therefore misaligned the Android mount stream in a packaged app. Spike 3 Android CI strips that one encode.rs field after `tools/setup-nsh.sh`; Windows keeps the profileName requirement and the harness binds `spike3-clue`. A full Rust core plus patched Java Android APK build remains pending for the fork.
- The windowed WebView local server must serve parallel or speculative browser connections; one idle socket previously blocked the beta navigation on Windows. The harness server now handles each connection on its own thread and answers favicon requests with 204.
- On Android, NSH applies token actions at a later commit, so retheme evidence now sequences apply and readback on separate animation frames; slow first frames on the emulator cannot collapse all steps into one tick.
- Android TSX cold-start TotalTime is lower than the Rust twin because `am start -W` reports the activity's first frame, not necessarily the TSX content frame; it is a platform launch-time measurement, not a first-content proof. Android TSX idle PSS is +8.24 MB (+23.66%) over the Rust twin, which is the one Verdict A miss; Windows private bytes are slightly lower for TSX (-0.31 MB).

## Decision

Decision: GO

The Spike 3 automated pass lines are met on Windows and the Android emulator: MD3 and shadcn tokens match the pinned utility, Rust runtime retheming works without restart on both platforms, 10,000-profile frame phases stay within the 5% over-budget line, clue cards follow engine title/URL updates, NSH has a ready bottom sheet, and the TSX/Rust twins were built and measured. Keep the lean pure Rust NSH shell. The hybrid TSX shell exit is not adopted because Verdict A is not met across both platforms (Android idle memory +23.66%, +8.24 MB; Windows meets both lines and Android cold start meets).

Exit taken if not GO (TSX shell if verdict A holds, otherwise option E): none for the Spike 3 GO; hybrid TSX shell not adopted; option E not triggered by this automated evidence.

Surprises, and design doc sections to change: design doc section 4 (and the Android packaging note) should record that the prebuilt v0.11.0 Android runtime classes.dex does not contain the fork's Java profile binding patches, so profileName fails closed only when the Java runtime is built from the fork (Spike 2 Gradle harness); packaged Rust-core apps must match the prebuilt runtime's mount encoding until a full patched Android runtime build is made. Section 4's "Bottom sheet" row should change from "Custom (check for a ready one during Spike 3)" to use NSH's ready `Sheet` (`crates/nsh-base/src/sheet.rs`). Dynamic color/theme text should note the confirmed Rust runtime path (`Theme::from_json -> set_tokens -> theme()`) and that the 2021 TonalSpot roles map cleanly onto shadcn names in NSH theme JSON. The design doc should also record that the TSX shell does not clear Verdict A on Android idle memory (+23.66%, +8.24 MB) and that Android `am start -W` cold start is activity first-frame time, not first content frame.

## Owner manual steps still pending

These are not automated in CI and remain for the owner on a real low-end phone and real Windows desktop. They do not use real accounts, origins, tokens or cookie values in the repo or logs.

1. Real low-end phone soak: install the Spike 3 harness APK on the A03 or chosen low-end phone, run the 10,000-profile retheme/frame/clue flow for 30 minutes with real interaction, record frame p50/p95/max and refresh rate, confirm the app is not killed by the low-memory killer, and record evictions/renderer kills.
2. Real-phone Verdict A and TSX-content cold start: install the Rust and TSX twin release APKs, measure cold start to first content frame (not only `am start -W` activity time) and 30 s idle PSS on the phone, median of 20 and 5; repeat Windows cold start and idle private bytes on a real desktop class machine with a physical display.
3. Camera and physical-screen frame check: film scrolling and searching on the real phone with a 120 fps or faster camera and compare against instrumented frame logs; confirm camera and real display refresh match the emulator/hosted runner findings.
4. Real-site sign-in and clue/page check: with a local gitignored config or a non-production test origin, sign in by hand in one profile, confirm the other profiles stay signed out, and confirm the packaged clue-card WebView updates title and URL against local or approved pages; never commit or log real origins, accounts, tokens or cookie values.
5. Full fork Android runtime build on hardware: the automated build and packaged-APK proof are now green in CI (`spike4-ci` run 52704909872 on `ce305c6`, artifact `spike4-android-report`; patched `classes.dex` with `ProfileBinding` and `androidx.webkit.ProfileStore`, fail-closed/read-back/A-B-Default isolation PASS; updated `spike3-ci` run 52700975282 and `spike-ci` run 52700975212 green on `3eb27f1`). On the real phone, install that packaged APK, re-run profileName binding, clue cards, frame time and Verdict A, and record whether Android TSX idle PSS stays under the proposed line on real hardware.
