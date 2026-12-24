# Windows bare harness for Spike 0

Status: bare NSH Rust app scaffold is present (`nsh.json`, `Cargo.toml`, `src/lib.rs`, `src/main.rs`). Do not compile harnesses locally on the owner laptop; build on the hosted Windows runner or the owner Windows machine. CI builds the executable artifact; owner runs it by hand.

## Purpose

One-view Windows harness for Spike 0 sign-in reality only. It is throwaway spike code, not product code: no profile UI, no rail, no tabs and no isolation claim.

## Bare-harness behavior

1. **Platform and engine**: Windows 10 1809 or later with WebView2 Runtime (Evergreen). The CI workflow checks the runtime and records its version. Record the runtime version in `results/0-result.md`.
2. **NSH pin**: `Cargo.toml` depends on `nsh-core = "=0.11.0"`, `nsh-base = "=0.11.0"` and `nsh-platform-windows = "=0.11.0"` (NSH tag `v0.11.0`, commit `02c8f4f`). The runner also installs the NSH CLI at `v0.11.0`.
3. **One view**: the app tree has exactly one `web_view(...)`. No tabs, no profile switcher and no side-by-side views.
4. **Default user agent**: the `web_view` builder never calls `.user_agent(...)` and no WebView2 user-agent override or header is added. No stealth or anti-detection code.
5. **JavaScript and DOM storage**: `.java_script_enabled(true)` and `.incognito(false)`. Storage, cookies and cache stay enabled on the app's WebView2 profile, which NSH keeps under `%LOCALAPPDATA%\org.strophe.spike0.windows\WebView2`.
6. **Local config only**: the config path is resolved at runtime in this order:
   - `--config <path>` command-line argument
   - `SPIKE_CONFIG` environment variable
   - `spike.local.json` in the current working directory

   The file must be local and is never committed. The harness reads only `sites[]` entries: `id`, `origin`, `signin_method`, `popup_expected`, `must_have`, `platforms`, `session_cookie_names`. Each `origin` must be `https://`; `https://REPLACE.invalid` is rejected as a placeholder. If the file is missing or invalid, the harness shows a red visible `CONFIG ERROR` banner, logs the error, and loads only the committed placeholder `https://REPLACE.invalid` as a visible error state. It never silently falls back to an example or a real site.
7. **Site-N selection without recompiling**: the top bar shows one button per `sites[]` entry (`Site-1`, `Site-2`, ...). Clicking a button changes the single view's URL. `--site <Site-N>` or `SPIKE_SITE` picks the starting entry; the default is the first entry.
8. **No page injection**: no scripts are injected into Site-N pages. The only inline scripts allowed in this spike are the probe server's own pages on localhost.
9. **Popup modes**:
   - `blocked` (default): stock NSH behavior. In NSH v0.11.0, `NewWindowRequested` always calls `SetHandled(true)` in `crates/nsh-platform-windows/src/native/web.rs`, so `window.open` and `target=_blank` open nothing.
   - `second-view`: selectable with `--popup-mode=second-view`, `SPIKE_POPUP_MODE=second-view`, or the in-app toggle. **Known blocker**: stock NSH v0.11.0 exposes no new-window event and hardcodes the block, so automatic popup handoff into a second view sharing the store is not possible without patching NSH. The flag is parsed, shown in the title and status bar, and logged, and the UI states that popup handoff is unavailable. See `docs/spike0-harness-notes.md` for the exact unblock step.
10. **Manual sign-in**: the owner signs in by hand. The harness never stores, autofills or logs credentials and never prints form fields, page text or page titles.
11. **No sensitive logs**: logs name only Site-N labels, popup mode and coarse state (`selected`, `page load finished`, `page load failed`). URLs, query strings, titles, account names, cookie values and page content are not logged. Navigation errors are logged with details redacted.
12. **Kill and relaunch**: closing or killing `spike0-harness-windows.exe` and starting it again reuses the same NSH app id, so WebView2 uses the same user data folder and keeps cookies and sessions. The title bar and status line show the active Site-N label and popup mode.
13. **Optional local probe URL**: `--probe-url http://localhost:8750/...` or `SPIKE_PROBE_URL` loads a localhost probe URL without editing committed files. This is not a Spike 0 pass line.

## CI build (hosted Windows runner)

The workflow `.github/workflows/spike-ci.yml` runs these steps. CI never reads `spike.local.json` and never uses secrets.

1. Check out the repository with first-party `actions/checkout`.
2. Check the WebView2 Runtime is present and print its version.
3. Set up Python with first-party `actions/setup-python` for the probe server smoke test.
4. Rust setup from the runner's rustup:

   ```powershell
   rustup toolchain install stable --profile minimal
   rustup default stable
   rustc --version
   cargo --version
   ```

5. Install the NSH CLI at `v0.11.0` from the official GitHub release archive with SHA-256 verification:

   ```powershell
   # Workflow step: Install NSH CLI v0.11.0 pinned (release archive + checksum)
   $version = 'v0.11.0'
   $asset = 'nsh-windows-x86_64.zip'
   $expected = '3872f4cb9644823488c3324f5f98fb683cda577813d0f3163d3d110a228822f6'
   $url = "https://github.com/longbridge/nsh/releases/download/$version/$asset"
   # Download $asset and $asset.sha256, compare both published and actual SHA-256
   # with $expected, expand, add nsh\bin to PATH, then assert nsh --version has 0.11.0.
   ```

   Official sources: `https://nsh.dev/docs/installation.md` (prebuilt binaries and version pinning) and `https://github.com/longbridge/nsh/releases/tag/v0.11.0` (tag commit `02c8f4f`). The official release also ships `install.ps1`, which pins with `$env:NSH_VERSION = 'v0.11.0'` and verifies the same `.sha256`. The workflow uses the direct archive download so the expected checksum is hardcoded in the workflow. Any download, checksum or version mismatch fails the job.

6. Build the harness in release mode:

   ```powershell
   cargo build --release --manifest-path harness-windows/Cargo.toml
   ```

   Output executable: `harness-windows/target/release/spike0-harness-windows.exe`.
   CI uploads it as the artifact `spike0-harness-windows-exe`.

7. Run the probe server smoke test on ports 8750 and 8751:

   ```powershell
   python probe-server/smoke_test.py --main-port 8750 --second-port 8751 --run ci-win
   ```

8. Start the probe server, then record a manual status file for the leak matrix. The one-view Spike 0 harness has no headless or slot probe mode (slots A/B/Default are Spike 1/2 work), so the CI step emits a warning and writes `results/ci-windows-probe-status.json` with `"status": "manual-todo"`. It does not fake a pass. CI runs localhost pages only; real Site-N sign-ins run by hand on the owner Windows machine, never in CI.

## Owner run steps

1. Build the artifact from CI and download `spike0-harness-windows-exe` (the executable `spike0-harness-windows.exe`). Alternatively, on the owner Windows machine with Rust and MSVC installed:

   ```powershell
   cargo build --release --manifest-path harness-windows/Cargo.toml
   ```

2. Prepare local config at the repository root (never commit it):

   ```powershell
   Copy-Item spike.example.json spike.local.json
   # edit spike.local.json locally with real Site-N origins
   git check-ignore -v spike.local.json
   ```

3. From the repository root, launch the harness with an explicit config path:

   ```powershell
   $env:SPIKE_CONFIG = (Resolve-Path .\spike.local.json).Path
   .\harness-windows\target\release\spike0-harness-windows.exe
   ```

   Or pass `--config` and choose the starting site:

   ```powershell
   .\harness-windows\target\release\spike0-harness-windows.exe --config .\spike.local.json --site Site-1 --popup-mode blocked
   ```

   Without `--config` or `SPIKE_CONFIG`, the harness looks for `spike.local.json` in the current working directory. To see a visible error state only, launch with no config file present: the red `CONFIG ERROR` banner appears and only `https://REPLACE.invalid` loads.

4. Confirm: one view, default user agent, JavaScript on, DOM storage on, config loaded from local `spike.local.json`. Record the WebView2 Runtime version and the harness commit in `results/0-result.md`.
5. In `blocked` mode, open a Site-N button and sign in by hand. New windows are blocked, matching stock NSH.
6. If blocked mode fails because a site needs a popup, record that. `second-view` mode is blocked by stock NSH v0.11.0 (see above); do not fake a popup pass. Record the blocker in the notes and results.
7. After a successful sign-in, record signed-in cookie names in `spike.local.json` only.
8. Kill and relaunch persistence check:

   ```powershell
   # close the harness window, or from Task Manager end spike0-harness-windows.exe
   # then relaunch with the same config:
   $env:SPIKE_CONFIG = (Resolve-Path .\spike.local.json).Path
   .\harness-windows\target\release\spike0-harness-windows.exe --site Site-1
   ```

   Open the same Site-N button again and confirm the session is still signed in. The same WebView2 user data folder under `%LOCALAPPDATA%\org.strophe.spike0.windows\WebView2` is reused.
9. Optional probe server: start `python probe-server/probe_server.py`, then launch with `--probe-url "http://localhost:8750/bridge?run=owner-win&slot=A"`.

## Known blockers

- Windows `second-view` popup mode cannot open popups in stock NSH v0.11.0 because NSH hardcodes the new-window block. The exact unblock step is recorded in `docs/spike0-harness-notes.md`.
- First real CI build (cargo build on hosted Windows) and owner real-site runs are unverified until the owner pushes the repository and runs the workflow.
