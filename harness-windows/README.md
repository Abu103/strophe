# Windows bare harness for Spike 0

Status: source and crate are not present in this repository yet. The build step below is a placeholder and fails closed until the harness is added. Do not compile harnesses locally on the owner laptop; build on the hosted Windows runner.

## Purpose

One-view Windows harness for Spike 0 sign-in reality only. It is throwaway spike code, not product code: no profile UI, no rail, no tabs and no isolation claim.

## Exact bare-harness requirements

1. **Platform and engine**: Windows 10 1809 or later with WebView2 Runtime (Evergreen) installed. Record the WebView2 Runtime version in `results/0-result.md`.
2. **NSH pin**: build against NSH tag `v0.11.0` (commit `02c8f4f`). Never track `main` or nightly.
3. **One view**: create exactly one web view in one window. No second profile, no side-by-side views and no tabs.
4. **Default user agent**: do not set the `userAgent` property, do not call any WebView2 user-agent override, do not add user-agent headers and do not apply stealth or anti-detection patches.
5. **JavaScript and DOM storage**: enabled, not incognito. Do not disable storage, cookies or cache.
6. **Local config only**: read the site list at runtime from a local path passed by `--config <path>` or environment variable `SPIKE_CONFIG`. Never embed, bundle or commit `spike.local.json`. Exit non-zero with a clear message if the file is missing or invalid. Load only `sites[]` entries: `id`, `origin`, `signin_method`, `popup_expected`, `must_have`, `platforms`, `session_cookie_names`.
7. **No page injection**: inject no scripts into Site-N pages. The only inline scripts allowed in this spike are the probe server's own pages on localhost.
8. **Popups, blocked mode (default)**: do not handle `NewWindowRequested`. `window.open` and `target=_blank` open nothing, matching stock NSH.
9. **Popups, second-view retry mode**: add a harness switch, for example `--popup-mode=second-view`. Handle the new-window request by creating a second web view in the same app and the same store (the single shared user data folder and cookie jar), with the same navigation, permission and download handling as the first view. This tests whether the popup patch is needed; it does not test per-profile isolation.
10. **Manual sign-in**: the owner signs in by hand. The harness must not store, autofill or log credentials, and must not print form fields or page text.
11. **No sensitive logs**: log at most the Site-N label and coarse state. Never log URLs with query strings or tokens, account names, cookie values or page content. Cookie names that look signed-in are written to `spike.local.json` by the owner only.
12. **Kill and relaunch**: closing or killing the process and starting it again must reuse the same web view user data folder so cookies and sessions persist. Provide a visible mode and site label so the owner knows which view is open.
13. **Probe server optional**: if a local URL can be opened without editing committed files, load `/bridge?run=...&slot=A` and `/perm?run=...&slot=A` from the local probe server to record observations. This is not a Spike 0 pass line.

## CI build steps (hosted Windows runner)

These mirror `.github/workflows/spike-ci.yml`. The runner supplies MSVC build tools and the Windows SDK. CI must never read `spike.local.json` and must never use secrets.

1. Check out the repository with first-party `actions/checkout`.
2. Check the WebView2 Runtime is present and print its version. Install the Evergreen Runtime if missing.
3. Set up Python with first-party `actions/setup-python` for the probe server smoke test.
4. Rust setup from the runner's rustup:

   ```powershell
   rustup toolchain install stable --profile minimal
   rustup default stable
   rustc --version
   cargo --version
   ```

5. Install the NSH CLI at the pinned tag `v0.11.0` (commit `02c8f4f`). This is marked TODO because the CLI install command has not been verified. The workflow fails closed at this step until the owner verifies the command, for example a pinned git source install with `--tag v0.11.0 --locked`. Never install from `main`.
6. Build the harness in release mode. Placeholder command once the crate exists:

   ```powershell
   cargo build --release --manifest-path harness-windows/Cargo.toml
   ```

   The workflow keeps this as a fail-closed placeholder until `harness-windows/Cargo.toml` exists.
7. Run the probe server smoke test on ports 8750 and 8751:

   ```powershell
   python probe-server/smoke_test.py --main-port 8750 --second-port 8751 --run ci-win
   ```

8. Run the leak matrix with the built harness once available. Save the report to `results/ci-windows-report.json` and upload it with first-party `actions/upload-artifact`.

CI runs localhost pages only. Real Site-N sign-ins run by hand on the owner Windows machine, never in CI.
