# Spike 0 harness notes

Date: 24 December 2026. Companion to `docs/Spike_plan.md` sections 1 and 5 (Spike 0), `docs/spike0-runbook.md`, and the harness READMEs.

Status update 30 December 2026: the automated blockers below are resolved. The repository is public with CI; `spike-ci` run 52700975212 (on `3eb27f1`), `spike1-ci` run 52700975328, `spike3-ci` run 52700975282 and `spike4-ci` run 52704909872 (on `ce305c6`) are green. The Windows and Android NSH CLI install, crate build, Gradle build, emulator `MULTI_PROFILE` assertion and popup patch are all verified. The residual leak-matrix `manual-todo` in `spike-ci` is superseded by the automated Spike 1 Windows and Spike 2 Android A/B/Default isolation verdicts. Real-phone items remain owner manual because the A03 was not connected in the 30 December session; see `results/2-result.md` and `results/3-result.md`. The blocker log below is kept as the original historical record.

## NSH CLI install verdict (pinned v0.11.0)

Verdict: a supported unattended install exists. The official release publishes prebuilt archives with `.sha256` checksums for Windows and Linux, and the official install scripts pin a version with `NSH_VERSION`.

Verified sources (checked 24 December 2026):

- `https://nsh.dev/docs/installation` and `https://nsh.dev/docs/installation.md`: prebuilt release binaries for macOS, Linux and Windows; `NSH_VERSION=v0.10.0` pin example; manual archive URLs at `https://github.com/longbridge/nsh/releases/download/<tag>/<archive>` with `<archive>.sha256`.
- `https://github.com/longbridge/nsh/releases/tag/v0.11.0`: tag commit `02c8f4fbae450c705340178e1ce34e49a44961c8`; assets include `install.ps1`, `install.sh`, `nsh-windows-x86_64.zip`, `nsh-linux-x86_64.tar.gz`, `nsh-linux-arm64.tar.gz` and matching `.sha256` files.
- `https://github.com/longbridge/nsh/releases/download/v0.11.0/install.ps1`: supports `$env:NSH_VERSION = 'v0.11.0'`, downloads `nsh-windows-x86_64.zip`, verifies `nsh-windows-x86_64.zip.sha256`, expands `nsh\bin\nsh.exe`, and adds it to PATH.
- `https://github.com/longbridge/nsh/releases/download/v0.11.0/install.sh`: supports `NSH_VERSION=v0.11.0`, verifies `nsh-linux-x86_64.tar.gz.sha256` with `shasum` or `sha256sum`, and extracts `nsh/bin/nsh`.
- `https://nsh.dev/docs/installation.md` mentions the GitHub Action `native-shell/setup-nsh@v1`. The workflow does not use it because CI policy allows first-party `actions/*` only unless a third-party action is pinned by a full commit SHA verified by the owner.

Pinned archive checksums used in `.github/workflows/spike-ci.yml`:

- Windows `nsh-windows-x86_64.zip`: `3872f4cb9644823488c3324f5f98fb683cda577813d0f3163d3d110a228822f6`
- Linux `nsh-linux-x86_64.tar.gz`: `518c8536ce9c4bbcf47b5827af70404027a2bb7d287c05f1537d0dbbdd4dc287`

Exact CI install commands now in the workflow:

Windows (PowerShell, fail closed):

```powershell
$version = 'v0.11.0'
$asset = 'nsh-windows-x86_64.zip'
$expected = '3872f4cb9644823488c3324f5f98fb683cda577813d0f3163d3d110a228822f6'
$url = "https://github.com/longbridge/nsh/releases/download/$version/$asset"
$work = Join-Path $env:RUNNER_TEMP 'nsh-v0.11.0'
New-Item -ItemType Directory -Force -Path $work | Out-Null
$archive = Join-Path $work $asset
Invoke-WebRequest -UseBasicParsing -Uri $url -OutFile $archive
$sum = (Invoke-WebRequest -UseBasicParsing -Uri "$url.sha256").Content
if ($sum -is [byte[]]) { $sum = [Text.Encoding]::ASCII.GetString($sum) }
$published = (($sum.Trim() -split '\s+')[0]).ToLowerInvariant()
if ($published -ne $expected) { throw "nsh published checksum $published does not match pinned $expected" }
$actual = (Get-FileHash -Algorithm SHA256 -Path $archive).Hash.ToLowerInvariant()
if ($actual -ne $expected) { throw "nsh archive checksum mismatch: $actual" }
Expand-Archive -Path $archive -DestinationPath $work -Force
$bin = Join-Path $work 'nsh\bin'
if (-not (Test-Path (Join-Path $bin 'nsh.exe'))) { throw 'nsh.exe not found in release archive' }
Add-Content -Path $env:GITHUB_PATH -Value $bin
$versionText = & (Join-Path $bin 'nsh.exe') --version
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
if ($versionText -notmatch '0\.11\.0') { throw "unexpected nsh version: $versionText" }
```

Linux (bash, fail closed):

```bash
version=v0.11.0
asset=nsh-linux-x86_64.tar.gz
expected=518c8536ce9c4bbcf47b5827af70404027a2bb7d287c05f1537d0dbbdd4dc287
url="https://github.com/longbridge/nsh/releases/download/$version/$asset"
work="$RUNNER_TEMP/nsh-v0.11.0"
mkdir -p "$work" results
curl -fsSL "$url" -o "$work/$asset"
curl -fsSL "$url.sha256" -o "$work/$asset.sha256"
published="$(awk '{print $1}' "$work/$asset.sha256" | tr -d '\r' | tr 'A-F' 'a-f')"
if [ "$published" != "$expected" ]; then echo "published checksum mismatch"; exit 1; fi
actual="$(sha256sum "$work/$asset" | awk '{print $1}')"
if [ "$actual" != "$expected" ]; then echo "archive checksum mismatch"; exit 1; fi
tar -xzf "$work/$asset" -C "$work"
test -x "$work/nsh/bin/nsh"
echo "$work/nsh/bin" >> "$GITHUB_PATH"
"$work/nsh/bin/nsh" --version | tee results/nsh-version.txt
grep -q '0\.11\.0' results/nsh-version.txt
```

The workflow step is named `Install NSH CLI v0.11.0 pinned (release archive + checksum)` in both jobs. Any download, checksum or version failure exits non-zero. The alternative official one-liner, also verified, is `$env:NSH_VERSION='v0.11.0'; irm https://github.com/longbridge/nsh/releases/download/v0.11.0/install.ps1 | iex` on Windows and `NSH_VERSION=v0.11.0 curl -fsSL https://github.com/longbridge/nsh/releases/download/v0.11.0/install.sh | sh` on Linux; the workflow avoids piping a network script into a shell and hardcodes the archive checksum instead.

## Windows harness design choices

- **Files**: `harness-windows/nsh.json`, `harness-windows/Cargo.toml`, `harness-windows/src/lib.rs`, `harness-windows/src/main.rs`.
- **NSH pin**: `nsh-core = "=0.11.0"`, `nsh-base = "=0.11.0"`, and Windows-only `nsh-platform-windows = "=0.11.0"` (tag `v0.11.0`, commit `02c8f4f`).
- **Single view**: one `web_view(...)` in `src/lib.rs`. `.java_script_enabled(true)` and `.incognito(false)`; `.user_agent(...)` is never called. No page scripts are injected.
- **Config selection mechanism**: resolved at runtime from `--config <path>` first, then `SPIKE_CONFIG`, then `spike.local.json` in the current working directory. The path is not compiled in and CI never reads it. Only `sites[]` entries are parsed. `https://REPLACE.invalid` or any non-HTTPS origin fails validation. A missing or invalid config shows a red visible `CONFIG ERROR` banner, logs the error, and loads only the placeholder `https://REPLACE.invalid` as a visible error state; it never silently falls back.
- **Site-N selection**: one top-bar button per `sites[]` entry switches the single `web_view` URL at runtime. `--site <Site-N>` or `SPIKE_SITE` chooses the starting entry; default is the first.
- **Popup mode**: `--popup-mode=blocked|second-view`, `SPIKE_POPUP_MODE`, and an in-app toggle. Default is `blocked`, which is stock NSH behavior. `second-view` is parsed and shown in the title and status bar and logged, but stock NSH v0.11.0 hardcodes `SetHandled(true)` on `NewWindowRequested` in `crates/nsh-platform-windows/src/native/web.rs` (around lines 1670 to 1688 of the tag), so automatic popup handoff is unavailable. See blockers below.
- **Persistence**: NSH Windows uses the app id `org.strophe.spike0.windows`, so WebView2 keeps its user data folder under `%LOCALAPPDATA%\org.strophe.spike0.windows\WebView2`. Killing and relaunching the executable reuses the same store.
- **Logging**: only Site-N labels, popup mode and coarse state; navigation error details are redacted. No URLs, titles, query strings, cookie values or page content are logged.
- **Build path**: CI runs `cargo build --release --manifest-path harness-windows/Cargo.toml` and uploads `harness-windows/target/release/spike0-harness-windows.exe` as artifact `spike0-harness-windows-exe`. `nsh.json` and `#[native_module]` are included so `nsh run` and `nsh package` can also mount the Rust root, but the CI build does not need generated NSH assets.

## Android harness design choices

- **Route chosen**: minimal Kotlin single-activity WebView fallback (`harness-android/app/src/main/java/org/strophe/spike0/MainActivity.kt`), explicitly Spike-0-only. Not an NSH packaged Rust-root app.
- **Reason**: NSH v0.11.0 `WebBox.java` does not implement `onCreateWindow`, so the Spike 0 second-view popup retry cannot work without patching NSH; NSH's Rust-root API also exposes no `WebViewFeature.isFeatureSupported(MULTI_PROFILE)` hook, which would force androidx.webkit AAR plus custom Java/JNI glue through `android.libraries` and multi-ABI NDK Rust builds for a one-day spike. The Kotlin harness directly satisfies the single WebView, config, popup retry and mandatory runtime `MULTI_PROFILE` assertion requirements.
- **Tradeoff**: same system WebView engine, default user agent, cookie jar, DOM storage and default data directory as a packaged NSH app, but it does not exercise NSH `WebBox` or the `window.nsh` bridge. Spike 2 still patches NSH `WebBox` in the fork.
- **Identity**: package `org.strophe.spike0`, label `Strophe Spike 0`, minSdk 29, targetSdk 35, debug build signed with the CI-generated debug key. No `SPOOFED` metadata or override extras. Debug is debuggable so CI can read the feature report through `adb shell run-as`; release builds are not distributed.
- **Config selection**: reads `files/spike.local.json` from app-private storage (`/data/data/org.strophe.spike0/files/spike.local.json`), pushed by the owner with `adb push` plus `run-as`. Missing or invalid config shows a visible `CONFIG ERROR` screen and refuses to open any site. HTTPS is required for Site-N origins.
- **Site-N selection**: one button per `sites[]` entry in a horizontal bar; tapping switches the single main WebView URL without recompiling.
- **Popup mode**: default `blocked` uses a `WebChromeClient` subclass that does not implement `onCreateWindow`. Second-view mode (`--ez second_view true` or in-app toggle) implements `onCreateWindow`, creates a second WebView overlay sharing the app's default WebView store and cookie jar, assigns the transport WebView and sends the message. Both modes use the same WebViewClient and settings.
- **Feature assertion**: on startup before config load, `MainActivity` calls `WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)` (androidx.webkit 1.12.1) and `WebView.getCurrentWebViewPackage()?.versionName`. It logs `SPIKE0_FEATURE MULTI_PROFILE=<bool> WEBVIEW_VERSION=<version>` under logcat tag `Spike0Harness`, writes `MULTI_PROFILE=...`, `WEBVIEW_VERSION=...`, `FEATURE_RESULT=PASS|FAIL` to app-private `files/spike0-feature.txt`, and shows a green or red on-screen banner. CI launches the app, reads `files/spike0-feature.txt` with `run-as` (falling back to logcat capture for the artifact), and hard-fails if `MULTI_PROFILE=true` is absent. No skip condition and no `continue-on-error`.
- **Build path**: `.github/workflows/spike-ci.yml` installs JDK 17, Android SDK `platforms;android-35` and `build-tools;35.0.0`, Gradle 8.9 (SHA-256 pinned), then runs `gradle --no-daemon :app:assembleDebug` in `harness-android`. APK output is `harness-android/app/build/outputs/apk/debug/app-debug.apk`, uploaded as artifact `spike0-harness-android-apk`.
- **Probe reachability**: the workflow runs `adb reverse tcp:8750 tcp:8750` and `adb reverse tcp:8751 tcp:8751`, starts the probe server, and optionally launches with `--es probe_url http://localhost:8750/bridge?run=...&slot=A` to confirm the reversed port reaches the host server. That check is not a Spike 0 pass line.

## Remaining blockers and exact unblock steps

1. **Windows second-view popup mode does not open popups.** Blocker: NSH v0.11.0 `crates/nsh-platform-windows/src/native/web.rs` hardcodes `args.SetHandled(true)` in the `NewWindowRequested` handler and exposes no new-window callback to apps. Unblock step: in a patched NSH checkout at tag `v0.11.0`, change that handler behind an opt-in flag to either leave the request unhandled (WebView2 opens its default popup window in the same user data folder and profile) or emit a new-window event that opens a second NSH `Window` with a second `web_view` in the same app id, then build the harness against the patch and record the patch in `results/0-result.md`. That is Spike 1 day 4 work (`docs/Spike_plan.md`).
2. **First real CI run has not happened.** Blocker: no local compiles of NSH, Windows or Android apps were allowed on the owner laptop, and the repository has no remote yet. The workflow YAML was parsed with Python `yaml.safe_load` only. Unblock step: owner creates/pushes the repository to GitHub and runs the `spike-ci` workflow; fix any first-run toolchain or dependency errors from the run logs, then record the harness commit and engine versions in `results/0-result.md`.
3. **Windows NSH CLI install and cargo build unverified on the hosted runner.** Blocker: workflow was written from official NSH v0.11.0 docs and release asset checksums but not executed. Unblock step: first CI run on `windows-latest`; confirm the NSH `--version` output contains `0.11.0`, cargo resolves `nsh-core`, `nsh-base` and `nsh-platform-windows` at `0.11.0`, and the exe artifact uploads.
4. **Android Gradle build and androidx.webkit resolution unverified on the hosted runner.** Blocker: workflow was written without a local Gradle run. Unblock step: first CI run on `ubuntu-latest`; confirm AGP 8.7.3 with Gradle 8.9 builds `app-debug.apk`, then confirm the emulator `MULTI_PROFILE` assertion logs `true`. If the emulator image WebView lacks `MULTI_PROFILE`, raise the system image API level and rerun.
5. **Windows and Android leak-matrix probes (slots A/B/Default) are not run in CI for Spike 0.** Blocker: the Spike 0 harness has one view and no headless or slot mode; the A/B/Default isolation matrix is Spike 1 (Windows) and Spike 2 (Android) work. Unblock step: implement profile-bound views and a headless/probe driver in the spike harness, or run the owner manual procedure in `docs/spike0-runbook.md`. CI marks these steps `manual-todo` in status JSON and emits a warning; it does not claim a pass.
6. **Real low-end phone behavior is unverified.** Blocker: CI emulator does not replace the real 3 GB RAM or less, ideally 32-bit Android 10 phone. Unblock step: owner installs `spike0-harness-android-apk` on the phone, pushes `spike.local.json` with adb, and runs the owner steps in `harness-android/README.md` and `docs/spike0-runbook.md`, recording device facts and the runtime `MULTI_PROFILE` output.
7. **Real Site-N sign-ins, default-UA behavior and kill/relaunch persistence are unverified.** Blocker: CI never reads `spike.local.json` and never calls real origins. Unblock step: owner runs the built Windows exe and Android APK by hand with local `spike.local.json`, tests blocked mode and second-view retry per platform, and records Site-N labels only in `results/0-result.md`.
8. **Android real-phone popup second-view and persistence are unverified.** Blocker: Kotlin harness behavior on the target phone WebView version is unverified until owner run. Unblock step: owner follows steps 6 and 7 in `harness-android/README.md` on the phone, including `--ez second_view true` and `am force-stop` relaunch.

## Explicitly not verified until the owner pushes and CI runs

- NSH CLI v0.11.0 archive download, checksum verification and `nsh --version` on both hosted runners.
- `cargo build --release` of `harness-windows` on `windows-latest` (crate resolution, MSVC build, WebView2 static loader link).
- `gradle :app:assembleDebug` of `harness-android` on `ubuntu-latest` (AGP, Kotlin, androidx.webkit, SDK licenses).
- Emulator boot and the real runtime assertion `WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)` in CI, including the hard-fail path if absent.
- `adb reverse` wiring and the optional probe reachability report.
- Owner-side runs on the real Windows machine and the real low-end Android phone, including real Site-N sign-in, popup retry and kill/relaunch persistence.
