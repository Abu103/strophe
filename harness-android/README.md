# Android bare harness for Spike 0

Status: the Gradle harness project and APK build path are not present in this repository yet. Build and install steps below are placeholders and fail closed until the harness is added. Do not compile Android apps locally on the owner laptop; build on the hosted Ubuntu runner.

## Purpose

One-view Android test build for Spike 0 sign-in reality only. It is throwaway spike code, not product code: no profile UI, no profile binding and no isolation claim. Spike 2 later patches NSH `WebBox.java` in the fork for real profiles.

## Exact bare-harness requirements

1. **Own identity**: FOSS test build with its own package name and own signing key. No `SPOOFED` metadata, no override extras and no impersonation of another package. No changed user agent.
2. **Engine**: use the system WebView provider. Record `dumpsys webviewupdate` and the runtime check for `WebViewFeature.MULTI_PROFILE`. Minimum floor for later product work is API 29, while Spike 0 runs on the real low-end phone (3 GB RAM or less, ideally 32-bit Android 10).
3. **One WebView**: exactly one WebView per view, JavaScript enabled (`setJavaScriptEnabled(true)`), DOM storage enabled (`setDomStorageEnabled(true)`), cookies enabled, not incognito. Do not call `setUserAgentString`.
4. **Local config only**: read `spike.local.json` at runtime from app-private storage (`files/spike.local.json`), pushed by the owner with adb. Never bundle it in `assets/` or resources. Show a clear error and exit or refuse to open a site if the file is missing. Parse only `sites[]`.
5. **Cleartext only for localhost**: test-build network security config may allow cleartext only to `localhost` and `127.0.0.1` for the probe server. All Site-N origins in `spike.local.json` must be HTTPS.
6. **No page injection**: add no JavaScript interfaces or `evaluateJavascript` calls to Site-N pages. The only scripts allowed are the probe server's own pages on localhost.
7. **Popups, blocked mode (default)**: do not implement `onCreateWindow`. `window.open` and `target=_blank` open nothing, matching stock NSH.
8. **Popups, second-view retry mode**: add a harness switch that implements `onCreateWindow` and opens the requested page in a second WebView in the same app. All WebViews share the app's default WebView data directory and cookie jar, so the second view shares the store. Keep the same WebViewClient and ChromeClient handling. This tests whether the popup patch is needed; it does not test per-profile isolation.
9. **Manual sign-in**: owner signs in by hand. The harness must not store, autofill or log credentials, page text or form fields.
10. **No sensitive logs**: log at most Site-N labels and coarse state. Never log URLs with query strings or tokens, account names or cookie values. Signed-in cookie names go in `spike.local.json` only.
11. **Kill and relaunch**: sessions must persist across `adb shell am force-stop <package>` and relaunch, using the normal WebView data directory. Do not clear cookies on exit.
12. **Probe server optional**: with `adb reverse tcp:8750 tcp:8750` and `adb reverse tcp:8751 tcp:8751`, the harness may open `http://localhost:8750/bridge?run=...&slot=A` and `/perm?run=...&slot=A` to record observations. This is not a Spike 0 pass line.

## CI build steps (hosted Ubuntu runner)

These mirror `.github/workflows/spike-ci.yml`. CI must never read `spike.local.json` and must never use secrets. CI uses localhost probe pages only, never real sites.

1. Check out the repository with first-party `actions/checkout`.
2. Set up JDK 17 with first-party `actions/setup-java` and Python with first-party `actions/setup-python`.
3. Enable KVM so the emulator can use hardware acceleration:

   ```bash
   echo 'KERNEL=="kvm", GROUP="kvm", MODE="0666", OPTIONS+="static_node=kvm"' | sudo tee /etc/udev/rules.d/99-kvm.rules
   sudo udevadm control --reload-rules
   sudo udevadm trigger --name-match=kvm
   ls -l /dev/kvm
   ```

4. Build the Android harness APK. Placeholder command once the Gradle project exists:

   ```bash
   ./gradlew :app:assembleDebug
   ```

   The workflow keeps this as a fail-closed placeholder until the harness project exists.
5. Create and start the newest emulator image whose WebView supports `MULTI_PROFILE`:

   ```bash
   sdkmanager "platform-tools" "emulator" "platforms;android-35" "system-images;android-35;google_apis;x86_64"
   echo "no" | avdmanager create avd -n spike-api35 -k "system-images;android-35;google_apis;x86_64" --force
   emulator -avd spike-api35 -no-window -no-audio -no-boot-anim -gpu swiftshader_indirect -no-snapshot
   adb wait-for-device
   ```

   Wait until `adb shell getprop sys.boot_completed` is `1`.
6. **Assert `MULTI_PROFILE` and fail, never skip.** The first check after boot must call the harness runtime check, which uses `WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)` on a recent androidx.webkit. If it returns false, the job fails and the owner picks a newer image. The workflow currently fails closed at this step because the harness check is a TODO placeholder. Do not use `continue-on-error` or an `if` skip.
7. Forward both probe ports:

   ```bash
   adb reverse tcp:8750 tcp:8750
   adb reverse tcp:8751 tcp:8751
   adb reverse --list
   ```

8. Install the harness APK and run the leak matrix:

   ```bash
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```

   The workflow keeps install and matrix run as placeholders until the harness exists. The matrix drives the probe server on the host through the reversed ports.
9. Pull the harness report and upload it with first-party `actions/upload-artifact` as `spike-ci-android-report`.

## Known blockers

- Android harness Gradle project and build path are not present yet.
- The `MULTI_PROFILE` runtime assertion is not wired yet; the workflow fails closed at the TODO step.
- Emulator probes are a merge-gate leak matrix, not a substitute for the real low-end phone in Spike 0 and Spike 2.
