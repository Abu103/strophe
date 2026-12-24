# Spike plan: multi-profile container browser shell

24 December 2026. Companion to the design doc. Spikes use throwaway harness code; no product implementation starts until they pass. Every pass line is a proposal until you confirm it (section 7).

## 0. Order and rules

Order: 0, then 0b only if triggered, 1, 2, 3. Stop at a no-go and decide before continuing.

- Real sites are Site-1 to Site-N. Their config file stays on your machine: never committed, uploaded, pasted into chat or read by CI.
- Results name Site-N only. No URLs with tokens, account names or cookie values in logs.
- No user-agent changes, no anti-detection, no scripts injected into real sites.

```text
spikes/
  harness-windows/   harness-android/   probe-server/
  spike.example.json   (committed)
  spike.local.json     (gitignored)
  results/             one file per spike
```

## 1. Runners and devices

Assumes GitHub Actions.

| Where | Runs | Never used for |
| --- | --- | --- |
| Hosted Windows runner | Build and Windows leak probes | Latency, RAM, real sites |
| Hosted Ubuntu runner with KVM and an Android emulator | Android leak probes | Latency, RAM, real sites |
| Your Windows machine | Spikes 0, 1, 3 | |
| Real low-end phone over adb (3 GB RAM or less, ideally 32-bit Android 10) | Spikes 0, 0b, 2, 3 | CI: a self-hosted runner on a public repo lets pull requests run code on your hardware |

**Windows job:** check the WebView2 Runtime is present (install the Evergreen runtime if not), record its version, build, start the probe server, run the matrix, upload the report.

**Android job:** pick the newest emulator image whose WebView supports MULTI\_PROFILE. The first step asserts the feature and **fails, never skips**. Run adb reverse for ports 8750 and 8751, install the harness, run, pull the report. Older images carry old WebViews, so low API levels are checked on the real phone.

Pin third-party actions by commit SHA.

## 2. Leak-probe server

One small local HTTP server on 127.0.0.1, ports 8750 (main origin) and 8751 (second origin for popups and redirects). localhost counts as a secure context, so service workers and Cache Storage work. The Android test build alone allows cleartext to localhost.

| Endpoint | Does |
| --- | --- |
| /set?run&slot | Writes a random value to every store and registers a service worker |
| /probe?run&slot | Reads every store and reports |
| /cache/{run} | Sends Cache-Control: max-age=3600 and counts server hits |
| /cookie/set, /cookie/echo | Sets an HttpOnly cookie; records what the server receives |
| /download | Needs the login cookie; returns an attachment plus Set-Cookie |
| /popup | Opens a window.open and a target=\_blank page that report their stores |
| /perm | Asks for camera and microphone; reports the outcome |
| /bridge | Reports typeof window.nsh |
| /report, /results | Collects JSON; shows a verdict per slot |

Slots are A, B and Default. Only the harness can open Default; the product has no path to it. Sequence:

1. Probe Default: empty.
2. Set A. Probe B and Default: absent. Probe A: present (positive control).
3. Set B. Probe A: still A's value.
4. Kill the process, relaunch, probe A and B.
5. Delete A, restart: A gone, B intact.

A new random run ID stops old data passing. A probe that errors is a fail, not "absent". A failed positive control voids the run.

## 3. Isolation proof per storage type

| Item | A does | Required result |
| --- | --- | --- |
| Script cookie | Sets it | B and Default: absent |
| HttpOnly cookie | Receives it | B and Default send none to the server |
| localStorage | Writes | B and Default: null |
| sessionStorage | Writes | B and Default: null (sanity check; it is per view anyway) |
| IndexedDB | Creates a record | Database absent elsewhere |
| Cache Storage | Puts an entry | Cache absent elsewhere |
| Service worker | Registers | No registration elsewhere; page not controlled |
| HTTP cache | Fetches a cacheable file twice | One server hit for A; B causes another |
| Permission | Grants | B is asked again, including by the shell's own grant store |
| Download | Downloads with login | Only A's cookie sent; Default jar unchanged |
| Popup | Opens one | It reads A's values |
| Renderer crash | Crashes, view rebuilds | Still A's values |
| Process kill | Relaunch | Each view back in its own profile |

Engine-level proof: on Windows, read back ProfileName and record a distinct ProfilePath per profile. On Android, the view's profile name matches the expected one and ProfileStore lists both.

## 4. Measurement

### Switch latency

Start: the shell receives the switch input. End: the first frame with the target's content is on screen. Measure warm (view live), cold (view not created) and restart switches separately, on local pages with one solid color per profile.

| Platform | Instrumented end point |
| --- | --- |
| Android | postVisualStateCallback, then the next Choreographer frame. Restart switch: logcat timestamps from tap to the same point |
| Windows | QueryPerformanceCounter. Cold: NavigationCompleted then the next composition commit. Warm: first commit after the visibility change |

Take 100 switches per case after one warm-up, release build; report p50, p95 and max. Film 10 switches per case with a 120 fps or faster camera, because these callbacks do not prove pixels reached the screen. If the two differ by more than a frame, the camera wins.

### RAM

Sample 1, 2, 4, 8, 16 live views (doubling until pressure), 30 s idle, 3 runs, median, plus marginal cost per view.

- Windows: sum private bytes over the app process and every process WebView2's GetProcessInfos lists.
- Android: close other apps and take a baseline. Sum Total PSS from adb shell dumpsys meminfo for the app process and each new WebView renderer process (compare adb shell ps -A before and after).
- Soak: 30 minutes of random switching with a harness-only least-recently-used eviction. Count evictions and renderer kills; watch logcat for the low-memory killer.

## 5. The spikes

### Spike 0: sign-in reality (1 day)

**Objective:** do the must-have sites sign in inside a bare web view?

1. Build a one-view harness per platform: default user agent, JavaScript and DOM storage on, reads spike.local.json.
2. Try each site with new windows blocked, as stock NSH behaves. If it fails, retry with popups in a second view sharing the store. This shows whether the popup patch is needed.
3. Per Site-N and platform: sign in by hand, kill and relaunch, confirm still signed in. Note which cookie names seem to mean signed in, in the local file only.
4. Record engine versions.

**Pass:** every must-have site signs in and survives restart on each platform it needs.
**Fail:** narrow the site promise or stop.
**Output:** results/0-result.md. A pass shows it works today, not that sites will keep allowing it.

### Spike 0b: microG (half day, conditional)

**Trigger:** a Site-N needing Google sign-in fails in Spike 0. Otherwise record "not needed".

**Objective:** can the shell, under its own identity, get a web session into one profile?

Setup: test APK with its own package name and key, no SPOOFED metadata, no override extras, a throwaway account. Test MicroG-RE on a phone with Google services, and upstream microG on a device or emulator without them. Record both versions.

1. Add the throwaway account in microG.
2. Pick it through AccountManager.newChooseAccountIntent (type app.revanced or com.google).
3. Call getAuthToken with weblogin:continue=(encoded https target). Accept consent; note whether the screen names your app.
4. Record URL returned (yes or no, never the URL) or the error.
5. Load it in a view already bound to profile A.
6. Confirm signed in in A, signed out in B and Default, and A still signed in after relaunch.
7. On a fresh install, deny consent: no token.
8. Retry the failing Site-N flow in A.
9. Remove the account and revoke its access.

**Pass:** steps 3 to 6 succeed on at least one build, **and** step 8 fixes the site that triggered the spike.
**Fail:** drop the route and say so. Needing an override, spoofed identity or changed user agent is a fail.
**Output:** results/0b-result.md.

### Spike 1: Windows (5 days, was 3)

**Objective:** bind profiles in patched NSH without losing input or layering, and size the whole patch.

| Day | Work |
| --- | --- |
| 1 | Vendor NSH at v0.11.0. Build an unpatched sample; record size, cold start and the input checklist baseline |
| 2 | Set ProfileName on every controller; read it back; destroy on mismatch. Force a failure and assert no view exists |
| 3 | Run probes. Expose the web view handle. Remove the bridge |
| 4 | Popups in the same profile with the same handlers; permission prompt. Prototype or estimate cookie read, suspend and memory target, profile delete |
| 5 | Input checklist, latency, RAM, patch table |

Input checklist: typing, IME, touch, pen if available, drag and drop, shortcuts while the page has focus, dialogs over the page, file picker, downloads, fullscreen, display-scale change.

**Pass:** section 3 holds; fails closed; no checklist regression; warm p95 at most 100 ms; cold at most 1 s; every patch item measured or estimated.
**Fail:** own host, or option E if the cause is NSH rather than the engine.
**Output:** results/1-result.md with a table of item, files, lines, done or estimated, rebase risk.

### Spike 2: Android (4 days)

**Objective:** real profiles at affordable RAM on a low-end phone, through patched WebBox in the packaged APK.

1. Record API level, ABI, RAM, WebView version, MULTI\_PROFILE and multi-process state.
2. **Day 1 gate:** the fork builds with androidx.webkit and runs from nsh package.
3. Bind the profile at both construction sites; check the name before first load; force a failure and assert no view.
4. Use the profile's cookie manager for downloads, and its service worker, storage and geolocation objects. Remove the bridge. Add the permission prompt.
5. Check what window.open does; if Spike 0 needs popups, add them with the profile bound.
6. Probes, renderer crash (load chrome://crash), process kill and restore, queued delete.
7. Force restart mode: set the data directory suffix before any WebView use.
8. Latency, RAM, soak.

**Pass:** section 3 holds; warm p95 at most 150 ms; cold at most 2.5 s; restart switch at most 4 s; app never killed in the soak; downloads, permissions, crash replacement and fullscreen still work.
**Fail:** raise the minimum spec, ship restart mode, or option E.
**Output:** results/2-result.md with the device facts and RAM curve.

If the phone lacks MULTI\_PROFILE, run steps 2, 7 and 8 only and record that concurrent profiles are untested; you then need a second phone that has it.

### Spike 3: MD3 (4 days, was 3)

**Objective:** NSH takes runtime tokens from Rust and stays smooth; settle verdict A.

1. Port color generation at a pinned version; emit MD3 and shadcn token names.
2. Change the seed from Rust while running.
3. Build rail, sheet and palette with 10,000 synthetic profiles; record frame times while scrolling and searching. Check for a ready bottom sheet.
4. Feed engine title and URL changes into clue cards.
5. Confirm a TSX interface can call the Rust core. If not, record it: the shell stays Rust. If so, build the twin and measure verdict A.

**Pass:** correct on both platforms; rethemes without restart; 95% of frames within one refresh interval.
**Fail:** TSX shell if verdict A holds, otherwise option E.
**Output:** results/3-result.md with the Rust and TSX table.

## 6. Go or no-go record

```text
# Spike N result
Date, harness commit, NSH commit, engine versions, device class
| Pass line | Target | Measured | Met |
Decision: GO / NO-GO / GO WITH CHANGES
Exit taken if not GO
Surprises, and design doc sections to change
```

## 7. Needed from you before Spike 0

### Local config template

Copy spike.example.json to spike.local.json, gitignore it, and add one entry per site.

```json
{
  "sites": [
    {
      "id": "Site-1",
      "origin": "https://REPLACE.invalid",
      "signin_method": "password | password+otp | qr | passkey | third-party",
      "popup_expected": "yes | no | unknown",
      "must_have": true,
      "platforms": ["windows", "android"],
      "session_cookie_names": []
    }
  ]
}
```

### Prerequisites

Set up now, no device or account needed: repo with the gitignore entry, Rust, MSVC build tools and Windows SDK, Android SDK, NDK and JDK, the NSH CLI at the pinned tag, CI enabled.

Hardware and accounts (do not name them in chat):

- A Windows machine (10 1809 or later) with the WebView2 Runtime.
- The low-end Android phone with USB debugging.
- One test account per Site-N that you can afford to lose, within that site's rules. Where a site allows one account per person, do not create a second.
- For 0b only: a throwaway Google account, both microG builds, and a device or emulator without Google Play services.

### Confirm or adjust

| # | Item | Proposal |
| --- | --- | --- |
| 1 | Android patch in the NSH fork (beyond decision 8) | Yes; a copied class will not build in the app |
| 2 | v1 floor | API 29 with restart fallback; API 28 later |
| 3 | Warm switch p95 | Windows 100 ms, Android 150 ms |
| 4 | Cold switch p95 | Windows 1 s, Android 2.5 s |
| 5 | Restart switch p95 | 4 s |
| 6 | RAM | App never killed in a 30-minute soak |
| 7 | Scrolling | 95% of frames within one refresh interval |
| 8 | Hybrid line | At most +10% and +150 ms cold start; +10% and +15 MB idle |
| 9 | Timeboxes in days (0, 0b, 1, 2, 3) | 1, 0.5, 5, 4, 4 |
