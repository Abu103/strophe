# Spike 0 runbook: sign-in reality

Owner procedure for Spike 0 in `docs/Spike_plan.md` section 5. Timebox: 1 day.

Objective: do the must-have sites sign in inside a bare web view with the default user agent, and stay signed in after kill and relaunch?

Rules:

- Real sites are called Site-1 to Site-N in notes, results and chat. Their origins, accounts and session cookie names live only in local `spike.local.json`.
- Never commit, upload or paste `spike.local.json`. CI must never read it.
- No user-agent changes, no anti-detection and no scripts injected into real sites.
- Sign in by hand. The harness does not store or type credentials.
- Stop at a NO-GO and decide before continuing. Start Spike 0b only if its trigger fires.
- No URLs with tokens, account names or cookie values in logs or results.

## 1. Local configuration

Run from the repository root.

1. Copy the template:

   ```powershell
   Copy-Item spike.example.json spike.local.json
   ```

2. Edit `spike.local.json` locally. Add one entry per must-have site. Keep `id` values as `Site-1`, `Site-2` and so on. Replace the placeholder origin locally, set `signin_method`, `popup_expected`, `must_have`, `platforms` and an empty `session_cookie_names` list.

3. Confirm the file is ignored and not staged:

   ```powershell
   git check-ignore -v spike.local.json
   git status --short
   ```

   Expected: `git check-ignore` prints the `.gitignore` rule for `spike.local.json`, and `git status --short` does not list it. If it was ever staged, run `git rm --cached spike.local.json` and keep the local file.

4. Never paste the file contents into chat, an issue, a pull request or CI.

## 2. Prerequisites

- Harness builds from the CI instructions in `harness-windows/README.md` and `harness-android/README.md`. Do not compile harnesses on the owner laptop.
- Windows machine: Windows 10 1809 or later with the WebView2 Runtime. Record the runtime version.
- Android: the real low-end phone (3 GB RAM or less, ideally 32-bit Android 10) with USB debugging enabled. An emulator does not replace the phone for Spike 0.
- Test accounts: one per Site-N that you can afford to lose and that follows the site's rules.
- Optional: the local probe server for `/bridge` and `/perm` observations. It is not needed for the sign-in pass lines.

## 3. Optional probe server

Start it only if the harness can open a local probe URL:

```powershell
python probe-server/probe_server.py
```

Main origin `http://localhost:8750`, second origin `http://localhost:8751`. On the phone:

```powershell
adb reverse tcp:8750 tcp:8750
adb reverse tcp:8751 tcp:8751
```

Stop the server with Ctrl+C when the run ends. Do not add probe origins to `spike.local.json` as real sites.

## 4. Windows procedure

For each must-have Site-N with `"windows"` in `platforms`:

1. Launch the bare Windows harness. Confirm: one view, default user agent, JavaScript on, DOM storage on, configuration loaded from local `spike.local.json`.
2. Record the WebView2 Runtime version and the harness commit in `results/0-result.md`.
3. First attempt: new windows blocked, matching stock NSH behavior. Open Site-N and sign in by hand.
4. Note whether sign-in completed without a popup or new window.
5. If blocked mode fails because the site opens a popup or new window, retry in second-view mode: popups allowed in a second view that shares the same store. Record the popup path as `no`, `yes` or `not needed`.
6. If sign-in still fails, record the failure for Site-N and continue with the next site. Do not fake a user agent or inject scripts.
7. After a successful sign-in, note the cookie names that look like the signed-in state in `spike.local.json` only, never in results or chat.
8. Kill the harness process completely, relaunch it, open the same Site-N and confirm the session is still signed in.
9. Add one row per Site-N and platform to the pass table and observations table in `results/0-result.md`, using Site-N labels only.

## 5. Android procedure

For each must-have Site-N with `"android"` in `platforms`:

1. Install the Android harness APK from the CI artifact on the real phone. Confirm it uses its own package name and key, with no spoofing and no impersonation.
2. Record device facts and engine version:

   ```powershell
   adb shell getprop ro.build.version.sdk
   adb shell getprop ro.product.cpu.abi
   adb shell cat /proc/meminfo
   adb shell dumpsys webviewupdate
   ```

   Also record the harness runtime check for WebView `MULTI_PROFILE` state.

3. If using the optional probe server, run the two `adb reverse` commands above.
4. Launch the harness. Confirm: one view, default user agent, JavaScript on, DOM storage on, configuration loaded from the local file pushed to app private storage.
5. First attempt: new windows blocked. Open Site-N and sign in by hand.
6. If blocked mode fails because a popup or new window is required, retry in second-view mode with popups allowed in a second view sharing the same store. Record the popup path as `no`, `yes` or `not needed`.
7. Note signed-in cookie names in `spike.local.json` only.
8. Kill and relaunch:

   ```powershell
   adb shell am force-stop <harness-package>
   ```

   Start the harness again, open the same Site-N and confirm the session is still signed in.
9. Add one row per Site-N and platform to `results/0-result.md`, using Site-N labels only.

## 6. Fill the result and decide

1. Complete `results/0-result.md`: date, harness commit, NSH commit, engine versions, device class, pass table rows, per-site observations, decision and surprises.
2. Keep the file free of real URLs with tokens, account names, cookie values and screenshots. Site-N labels only.
3. Pass line: every must-have site signs in and survives kill plus relaunch on each platform it needs.
4. If any pass line fails, narrow the site promise or stop. A pass means it works today, not that sites will keep allowing it.
5. Spike 0b trigger: any must-have site needing Google sign-in failed in Spike 0. If the trigger fires, follow `docs/Spike_plan.md` section 5 Spike 0b. Otherwise write "not needed" for Spike 0b.
6. Record the decision in `results/0-result.md`: GO, NO-GO or GO WITH CHANGES. If not GO, record the exit taken.

## 7. Cleanup

- Stop the probe server and any harness process.
- On the phone, remove port forwards if you used them:

  ```powershell
  adb reverse --remove-all
  ```

- Confirm `git status --short` does not list `spike.local.json` and that no local captures or logs are staged.
- Keep `spike.local.json` local. Do not archive it in the repository.
