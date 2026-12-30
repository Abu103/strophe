# Multi-profile container browser shell: architecture design

Prepared by Claude, 24 December 2026. Checked against NSH v0.11.0 (commit 02c8f4f) source and vendor docs. Architecture only: interfaces are illustrative, nothing has been built or run. Revised the same day: owner decisions 1 to 8 are final (section 10), builder-check corrections are folded in, and verdicts A, B and C are in sections 2, 8 and 9. The spike plan is a separate file.

## 0. Read this first

The design is feasible on the OS web engines, but not with NSH’s stock web view. NSH has no profile control and has declined to add it upstream, so the shell carries a patched NSH fork covering the web view on Windows and Android. **The Android half goes beyond decision 8 and needs your confirmation** (section 2). Three things can still sink the product, and Spike 0 and Spike 2 test them before anything else is built:

- Sites may refuse sign-in inside an embedded web view. Google blocks OAuth there, naming Android WebView. Faking the user agent is out of scope, so there is no proven workaround inside the constraints (microG is tested in Spike 0b).
- The lowest-end Android phones may not support multiple profiles at all.
- NSH is about ten weeks old (first commit 14 October 2026; 2,869 of its 5,764 commits landed since 1 December).

### Corrections to the supplied facts

| Claim | Finding | Effect |
| --- | --- | --- |
| NSH WebView is a WebView2 child window on Windows | **Wrong at v0.11.0.** It is a WebView2 composition controller (visual hosting); NSH dialogs and sheets draw over the page. NSH’s own web view docs still say child window. | Overlays work. A home-made child-window host would lose this. |
| Documented props are only src, html, baseUrl | **Wrong.** Also allowOrigin, allowNavigation, injected scripts, javaScriptEnabled, scrollable, userAgent, incognito, zoomable. None selects a profile. | The conclusion holds: no profile control. |
| (not stated) Stock NSH isolation | Windows: one user data folder per app. Android: cookies and web storage are one store for all web views; incognito only skips HTTP cache and form data. | Pure NSH fails the requirement. |
| (not stated) New windows | NSH deliberately opens nothing for window.open and target=\_blank. | Popup sign-in flows break until patched. |
| WebView2 ProfileName shares one browser process; separate user data folders spawn a process group each | **Confirmed.** | As designed. |
| Each live Android profile costs a renderer process | **Confirmed.** WebView normally has one renderer per app; each profile gets its own. | This is the RAM floor. |
| MULTI\_PROFILE is gated by provider version and multi-process mode | **Gating confirmed.** Some low-memory devices run the renderer in-process: 32-bit API 26–29 on older WebViews, Android 10 only since M139. | Check at runtime, never by OS version. The multi-process requirement itself was not confirmed in vendor docs. |
| Fallback: setDataDirectorySuffix | **Needs API 28.** NSH’s minimum is API 26. | Android 8.x without MULTI\_PROFILE is single-profile only. |
| Cookie presence and expiry from Android CookieManager | **Partly wrong.** The platform CookieManager gives no expiry. androidx CookieManagerCompat.getCookieInfo does, when GET\_COOKIE\_INFO is supported. | Without it the matrix shows present or absent only. |
| NSH minimums | Android 8.0 (API 26), Windows 10 1809. | Android 8 and 9 stopped receiving Chrome updates after version 138, so their engine is likely stale. |
| (not stated) Page bridge | Stock NSH adds a window.nsh.postMessage bridge to pages on Windows and Android. | Breaks the no-injection rule. Remove it in the fork. |
| (not stated) Camera and microphone | Once the app declares them, NSH grants them to any page with no per-profile prompt (the OS asks once per app). | Fails AC3. The shell must ask per profile and origin. |
| (not stated) Android downloads | WebDownloads reads and writes the global CookieManager. | A profile’s download would use and fill the Default cookie jar. Fails AC1 and AC6. |

## 1. Requirements and isolation acceptance criteria

### Functional

- Any number of profiles, each with isolated cookies, localStorage, sessionStorage, IndexedDB, Cache Storage, HTTP cache, service workers and permissions.
- Switch without logging out, keeping the equivalent page where it is safe to.
- Always show which profile is active; show every other profile’s cached account health.
- User-defined pinned sites. No built-in site list.
- One profile visible at a time; every other profile shows a clue card (section 4).
- No tabs in v1: one view per profile, and site pills change what it shows. Extra views cost memory and complexity that low-end devices can least afford.
- Full navigation inside the view. Pinned sites are shortcuts, not the only reachable pages.
- v1 floor, proposed and to confirm: Android 10 (API 29), with the restart fallback where MULTI\_PROFILE is missing. API 28 support later.

### Limits are policies, not constants

| Limit | Derived at runtime from | User control |
| --- | --- | --- |
| Live web views | Available memory, OS low-memory threshold, measured cost per view (section 3.6) | Optional cap, or keep-alive per profile |
| Disk warning per profile | Profile bytes against free space | Override per profile |
| Expiring-soon window | The cookie’s own observed lifetime | Override per pinned site |
| Rail versus search-first | Visible rail height and how the user actually switches | Force either mode |
| Profiles, sites, accounts | No limit | None needed |

### Acceptance criteria

| ID | Criterion |
| --- | --- |
| AC1 | A value written in profile A to cookies, localStorage, sessionStorage, IndexedDB, Cache Storage or a service worker registration is invisible in B, and still visible in A (positive control). |
| AC2 | A cacheable response fetched in A is fetched from the server again in B. |
| AC3 | A permission granted in A is asked again in B, including permissions the app itself stores (camera, microphone). |
| AC4 | Fail closed: if the requested profile cannot be bound, no web view is created. There is no code path to a shared store. |
| AC5 | The bound profile name is read back and compared before the first navigation. A web view’s profile never changes. |
| AC6 | The engine’s Default profile is never a user profile, and stays empty through the whole test run. |
| AC7 | After an OS kill or eviction, each view is restored into its original profile. |
| AC8 | A deleted profile’s ID is never reused, and its data folder is gone (or queued and gone after restart). |
| AC9 | A provider downgrade that removes profile support opens nothing; it shows the locked-mode screen. |

Not claimed: separate IP, separate device fingerprint, or unlinkability. The server can correlate profiles.

## 2. Options compared

| Option | Isolation likelihood | Low-end Android RAM | Binary size | Cold start and switch | Maturity risk | Solo upkeep | Play exposure |
| --- | --- | --- | --- | --- | --- | --- | --- |
| A. Stock NSH WebView element | None on either platform | One renderer | Small | Fast, but no profiles | High (NSH) | Low | Looks like a plain wrapper |
| B. NSH shell plus owned profile hosting | High if spikes pass | Renderer per live profile | Small | Fast | High (NSH) | Medium to high: a fork and two hosts | Low |
| C. Tauri 2 plus wry | Windows: separate data folders. Android: data directory is unsupported, so you write the same host as B | As B, plus a web view for the UI itself | Small | Extra UI web view to start | Low | Medium | Low |
| D. Electron partitions | Strong on desktop | No Android | Large (bundled Chromium) | Heavy | Low | Desktop only | Not applicable |
| E. Native apps plus shared Rust core (Compose on Android) | High; direct platform APIs | Renderer per live profile | Small | Fast | Lowest on Android | Two UIs to maintain; MD3 is free in Compose, hand-built on Windows | Low |
| F. CEF embedding | Strong on desktop (request contexts) | No official Android port | Large | Heavy | Low on desktop | High | Not applicable |

**Engine floor:** no shell choice removes the Chromium cost. On Android every live profile adds a renderer process. The shell language changes only what sits around it.

**Recommendation: B, because NSH is locked, with a written exit.** Without that lock I would choose E: Compose gives first-party MD3, direct access to androidx.webkit and no framework churn. Keep the core crate free of NSH types so that moving to E replaces only the UI and hosts. Take the exit if Spike 2 or 3 fails for NSH reasons rather than engine reasons.

D and F violate the no-bundled-Chromium constraint and cannot serve Android. They are listed for comparison only.

### Verdict A: when a hybrid TSX shell is acceptable (for you to confirm)

Build the same rail and sheet twice, in Rust and in TSX, as release builds, on the low-end phone and the Windows machine. Accept hybrid only if it brings a feature you want **and** both lines hold on both platforms:

| Measure | Method | Proposed line (TSX minus Rust) |
| --- | --- | --- |
| Cold start to first shell frame | Process killed each time, median of 20 | At most +10% and at most +150 ms |
| Idle memory, no web view | 30 s after start: Android PSS, Windows private bytes, median of 5 | At most +10% and at most +15 MB |

The percentage protects a fast baseline and the absolute cap protects a slow one. No web view, because the engine’s cost is the same in both and would hide the difference. Spike 3 confirmed that a TSX interface can call the Rust core on Windows and Android (`tsx_called_rust=true`) and measured both lines. On the owner Windows 11 laptop both lines are met (cold +3.63%, idle -0.06%); latest CI run 52752438743 on `89bdacd` also meets both Windows lines (+7.51% cold, -2.81% idle), while run 52700975282 on `3eb27f1` missed cold start by percentage (+11.28%, +11.42 ms, under the +150 ms cap) and met idle memory. Android meets cold start but misses idle memory on every CI run (+21.37%, +7.71 MB PSS on `89bdacd`; +19.49%, +7.39 MB on `3eb27f1`; +23.66%, +8.24 MB on `87dffcf`) and on real Samsung A03 hardware on phonedriver's hidden display (cold start 332.5 ms Rust vs 349.5 ms TSX, +5.11% met; 30 s idle PSS 65.88 MB Rust vs 76.91 MB TSX, +16.74% and +11.03 MB, misses the +10% line while staying under the +15 MB cap). Android `am start -W` TotalTime is the activity first-frame time, not the first content frame, so the emulator cold-start figure is a launch-time measurement; the A03 cold-start figure is device logcat `ActivityTaskManager START` to each twin's first-RAF `SPIKE3_TWIN_READY` marker. Verdict A is not met across both platforms, including on real phone hardware, so the shell stays pure Rust NSH.

### Which form of B

**Windows: patch NSH’s web view, do not write a new host.** WebView2 takes the profile name only when the controller is created, and NSH creates it internally. The patch is more than two hooks, and Spike 1 sizes all of it:

| Item | Stock v0.11.0 (web.rs) | Patch |
| --- | --- | --- |
| Profile at controller creation | Options are set only for incognito; otherwise the default profile is used | Always set ProfileName. No path to the default profile (AC4) |
| Web view handle | Not exposed | Expose it to the host |
| Cookie health | No cookie API | Read through the profile’s cookie manager |
| Suspend and delete | No TrySuspend or profile delete | Add both |
| New windows | NewWindowRequested is marked handled and nothing opens | Open in the same profile with the same navigation, permission and download handlers |
| Script bridge | window.nsh added to pages | Remove |
| Camera and microphone | Allowed outright when declared | Prompt per profile and origin |
| Current URL and title | Title read at navigation events; no SourceChanged or DocumentTitleChanged subscription | Read the URL from the engine at switch time; subscribe for titles |

The profile name also has to be passed down from the Rust WebView element (expected, not checked).

- A composed native component with your own controller also layers correctly, but the component interface gives a simplified pointer stream and no drag events, so multi-touch, pen and drag-and-drop would suffer.
- A child-window component is easiest and sits above everything NSH draws, hiding sheets and the command palette.

**Android: patch NSH’s WebBox.java in the same fork.** Keep its downloads, permission requests, renderer-gone replacement and fullscreen handling; no fresh WebView class. A copy inside the app will not do: WebBox, its base classes and its helpers are package-private, and NSH’s Mounter and Backdrop look for WebBox by type. In order:

1. Call setProfile right after new Page(...) and before attach(), at **both** construction sites: first creation and revive(). Missing the second would silently rebuild a crashed view on the Default profile.
2. Make WebDownloads use the bound profile’s CookieManager.
3. Remove the nsh JavaScript interface.
4. Prompt for camera and microphone per profile and origin.

If Spike 0 shows that popups are needed, a window created through onCreateWindow is a third construction site and needs setProfile too.

androidx.webkit goes under android.libraries, and Spike 2 must show that NSH’s Java builds against it. **Decision 8 approved a Windows patch only: confirm that the fork may patch Android too.**

**Android runtime packaging (automated proof green).** The prebuilt v0.11.0 Android `classes.dex` shipped by the release CLI does not contain the fork's Java profile binding patches, so `nsh package --target android` packages the fork's Rust core against a runtime that ignores the extra `profileName` field. The patched-runtime build path compiles the fork's Android Java with patches 0001 to 0010 plus androidx.webkit 1.12.1 into one `classes.dex` (`harness-spike4/tools/build-android-runtime.sh`), passes it to packaging via `NSH_RUNTIME`, and removes the `encode.rs` `profileName` strip workaround from `spike3-ci`. Patch 0010 adds the restart-mode data directory suffix and queued profile delete startup hooks; `spike2-ci` run 52752438723 on `89bdacd` and the real Samsung A03 run `phone1798638410` prove them. The arm64-enabled APK path is now built in CI: `spike3-ci` run 52764881771 and `spike4-ci` run 52764881869 on `a669e39` package both `lib/x86_64` and `lib/arm64-v8a`. Real-phone proof: the `Spike4Harness.apk` from run 52764881869 ran on the Samsung A03 and printed `SPIKE4 VERDICTS PASS` for ProbeActivity fail-closed/read-back/A-B-Default isolation and NSH Rust AppActivity profile binding/navigation; the Spike 3 arm64 APKs from run 52764881771 passed the functional harness and Verdict A on the same phone hidden display. CI proof: `spike4-ci` run 52704909872 on `ce305c6` passed the packaged APK fail-closed, read-back and storage-isolation verdicts with `Lcom/longbridge/nsh/ProfileBinding;` and `Landroidx/webkit/ProfileStore;` in the packaged `classes.dex`; the updated `spike3-ci` run 52700975282 and `spike-ci` run 52700975212 passed on `3eb27f1`. On 30 December 2026 the packaged Spike 3 harness and Rust/TSX twins from run 52700975282 were run on the owner Windows 11 laptop (WebView2 159.0.4402.78): functional harness PASS and Verdict A met both lines. Real-phone hardware verification remains owner-manual because the A03 was not connected in that session.

Upstream closed per-web-view profiles as not planned ([issue 1388](https://github.com/longbridge/nsh/issues/1388)), so plan to carry all of this (fork rule in section 9).

## 3. Recommended architecture

### 3.1 Layout

```text
core/            pure Rust, no NSH: registry, ordering, recency, search,
                 budget policy, health model, routing, config export
engine-api/      the trait and types below
host-windows/    profile prop glue, cookies, suspend, delete, process failures
host-android/    profile glue and feature checks (Java patch lives in vendor/nsh)
md3/             seed to color roles, type, shape, motion tokens
ui/              NSH Rust components (rail, sheet, palette, matrix)
app/             wiring, packaging, nsh.json
vendor/nsh/      pinned fork, patch kept minimal
tests/leak/      isolation probe server and matrix
```

### 3.2 Shell-to-host boundary

```rust
pub struct ProfileId(Ulid);          // also the engine profile name
pub enum Mode { Concurrent, RestartToSwitch, SingleOnly, Locked }
pub enum EngineError { ProfileUnavailable, BindingMismatch, ProviderMissing }
// deliberately no "fell back to default" outcome

pub trait EngineHost {
    fn mode(&self) -> Mode;
    fn open(&mut self, p: ProfileId, at: &Url) -> Result<ViewId, EngineError>;
    fn set_visibility(&mut self, v: ViewId, s: Visibility);
    fn save(&mut self, v: ViewId) -> RestoreState;
    fn close(&mut self, v: ViewId);
    fn cookies(&self, p: ProfileId, url: &Url) -> Option<Vec<CookieMeta>>; // None: not readable now
    fn delete_profile(&mut self, p: ProfileId) -> DeleteOutcome; // Done | AfterRestart
}
```

### 3.3 Platform hosts

**Windows.** One user data folder, one ProfileName per profile. Use TrySuspend (hidden views only) and the Low memory usage target for inactive views, Profile.Delete for removal, and ProcessFailed for recovery. Reading a profile’s cookies needs a live view in that profile, so health is refreshed only while one is live.

**Android.** Check MULTI\_PROFILE, then call WebViewCompat.setProfile immediately after construction, before any other call on the view. Use the profile's own CookieManager, WebStorage, ServiceWorkerController and GeolocationPermissions; any global accessor is a bug (lint for it). WebBox already replaces the view when its renderer dies; keep that, with the profile bound first. deleteProfile throws if the profile was loaded in this process, so deletion is queued and run at next start before anything loads. Fork patch 0010 implements both startup hooks in `ProfileBinding` and calls `prepareProcess` at the top of `AppActivity.onCreate`; Spike 2 CI verifies that a late suffix call fails closed after WebView initialization, that cookie and localStorage survive a force-stop under the same suffix and stay absent under a different suffix, and that a queued delete drains before any WebView loads.

**Restart fallback (API 28+, no MULTI\_PROFILE).** One live profile at a time. Persist the target, restart the process, call setDataDirectorySuffix before any WebView or CookieManager use. Do not declare one Android process per profile: manifest processes are static, which hardcodes a profile count. Data does not migrate between the two modes; users sign in again.

### 3.4 Data model

```text
Profile    id, label, monogram, seed_color, order_key, last_used,
           account_hint, note (both typed by user), last_title, last_origin,
           settings_overrides, keep_alive, updated_at, state: active | pending_delete
View       profile_id, url, title, restore_blob   // exactly one per profile in v1
PinnedSite id, origin, start_url, title, session_cookie_names[]
Health     (profile_id, site_id) -> status, expires_at, checked_at   // sparse
Route      origin -> ask | profile_id
```

One SQLite database, indexed on last\_used and order\_key, with a prefix-indexed full-text table over labels, hints, notes, last page titles and pin titles. order\_key is a fractional index so reordering never renumbers. New profile colors step the hue by the golden angle from a counter, which avoids comparing against every existing profile.

### 3.5 On-disk layout

| Item | Windows | Android |
| --- | --- | --- |
| App database | %LOCALAPPDATA%\\app-id\\app.db | app files directory |
| Engine data | %LOCALAPPDATA%\\app-id\\WebView2, profiles managed beneath it | WebView-managed; treat the layout as private |
| Downloads | Downloads\\AppName\\ProfileLabel | a per-profile subfolder of Downloads |

Set android.allowBackup to false in nsh.json. The default is true, which would let session cookies into cloud backups; with false NSH also excludes data from device transfer.

### 3.6 Engine lifecycle and budgets

```text
cold -> creating -> visible <-> hidden -> suspended -> evicted (state saved) -> cold
```

```text
cost      = moving average of measured memory added per live view
reserve   = OS low-memory signal or threshold
admit     = floor((available - reserve) / cost)
budget    = max(1, min(user_cap or unlimited, live + admit))
on pressure: evict least recently used, sample again, repeat until clear
```

- On Android the app cannot read the isolated renderer’s memory directly, so cost is estimated from available-memory deltas. It is noisy, which is why pressure events override the estimate. Do not rely on onTrimMemory running levels: recent Android no longer delivers them.
- Never evict the visible view or a keep-alive profile. Also skip views playing audio or downloading where detectable. Unsaved form input cannot be detected without page scripts, so say so in the UI.
- Restore: Android saveState/restoreState keeps the back and forward list, not page state. Windows restores URL and title only. Scroll position and form input are lost.
- Flush cookies before eviction and when backgrounded on Android.

### 3.7 MD3 on NSH themes

NSH themes use shadcn-style token names but accept custom tokens. Emit both: MD3 roles under their own names (primary-container, surface-container-high, outline-variant and so on), and the shadcn names mapped onto them so nsh/base controls inherit the look. Add the 15 type styles, the shape scale and spring-based motion schemes.

| Component | Built from |
| --- | --- |
| Navigation rail, chips, cards, FAB, icon buttons, badges | Views and Button on NSH List |
| Site pills, segmented buttons | nsh/base ToggleGroup |
| Command palette, search | nsh/base Command and Combobox |
| Dialogs | nsh/base Dialog and AlertDialog |
| Bottom sheet, navigation bar | nsh/base Sheet (`crates/nsh-base/src/sheet.rs`, overlays); ready sheet confirmed by Spike 3 |

**Dynamic color.** Android 12+: take the system accent as seed (NSH exposes accentColor) or read the system tonal palettes over JNI. Older Android: a user-chosen seed. Windows: the system accent. Generate roles in Rust with a pinned port of Google’s color utilities. Spike 3 confirmed the Rust runtime theme path: `nsh_base::Theme::from_json` -> `nsh_core::element::set_tokens` -> `nsh_base::theme()`; changing the seed from Rust rethemes the running app without a restart on Windows and Android, and the 2021 TonalSpot MD3 roles map cleanly onto shadcn token names in NSH theme JSON. Profile identity colors are independent of dynamic color so a wallpaper change never recolors a profile.

## 4. UX

### Desktop

- A virtualized navigation rail: monogram tile per profile, active pill plus bar, attention dot, tooltip with name, account hint and last used.
- Rail order is user-arranged and stable, so number-row shortcuts (Ctrl plus digit) map to the first positions and do not move on their own. Ctrl+Tab goes to the previous profile; Ctrl+K opens a palette over profiles and pinned sites.
- Shortcuts must also work while the page has focus, through WebView2 accelerator key handling.

### Android
- A top-bar profile chip opens a searchable bottom-sheet grid sorted by recency: two taps to switch.
- Long-press the chip for the previous profile.

### Telling profiles apart

With a dozen profiles nobody remembers what the ninth one holds, so each profile shows a clue card:

- Label, monogram and color.
- Account hint and an optional one-line note, both typed by the user.
- Last page title, site and time, taken from engine title events with no page script.
- Health dots for pinned sites.

Desktop shows the card on rail hover and in the Ctrl+K palette. Android shows two lines per tile in the sheet. Search covers every field. No screenshots in v1: they put another account’s content on screen. A per-profile switch hides the page title.

### Switching and context

Each profile has one view. If the target’s view is already on the same origin, show it as it is. Otherwise navigate it to **the same origin and path, with query and fragment removed**; Back returns to where it was. A full URL can carry account IDs, emails or tokens from profile A into a request made as B, which is cross-profile bleed created by the shell itself. A pinned site may opt into keeping the query. Paths can also identify an account, so offer the site’s start page as a per-site rule.

### Navigation

- Links and redirects work across hosts. NSH needs webview.hosts set to "\*" for this (http and https only).
- A site pill loads that pinned site in the profile’s one view. Off a pinned site, no pill is selected.
- With no address bar, the identity strip also shows the current host, with Back, Forward and Reload. Without the host, a look-alike page is hard to spot.
- New windows open in the same profile.
- The shell asks for camera and microphone per profile and origin, and stores the answer per profile.

### Wrong-account safety

A permanent identity strip (tint, monogram and label) in the top bar, the same identity in the window title, and a brief label overlay on every switch. Never rely on color alone.

### Account-health matrix

Profiles as rows, pinned sites as columns, icon plus text in each cell. States: present (with expiry), expiring soon, session cookie (no expiry), absent, unknown. Every cell shows when it was checked. The user marks which cookie names mean signed in for each site. Tapping a cell opens that profile at that site.

**It proves only that the device holds a cookie.** It cannot show that the server still accepts it, and it misses sites that keep tokens in localStorage or IndexedDB.

Health is always per site. Cards, rail dots, Android tiles and the matrix never show one signed-in state for a whole profile; a dot only says that some site needs a look. Unknown is a normal state: show it, do not guess.

### Mockup revisions needed (not redrawn yet)

1. Remove “No address bar. Only your pinned sites.” Add the current host, Back, Forward and Reload.
2. Android tiles: replace the single status per profile with per-site lines.
3. Say cookie present, absent or unknown, with the time checked, instead of signed in or out.
4. The rail’s attention dot names the sites that need a look.
5. Site pills are shortcuts, selected only while the view is on that site. Label them Site-1, Site-2 and so on.
6. Add states: a popup inside a profile, the camera and microphone prompt, locked mode.

## 5. Isolation edges and failure modes

### Bleed beyond web storage

| Channel | Policy | What remains |
| --- | --- | --- |
| Downloads | Per-profile folder, profile’s own cookie jar | Files on disk are readable by any profile through a file picker |
| Camera and microphone | Prompt per profile and origin | The OS grant is app-wide |
| Page-to-app bridge | Removed | None intended |
| Clipboard | System-wide, cannot be isolated | Say so |
| File pickers | System picker, user-initiated | Shared filesystem |
| Drag and drop between windows | Block cross-profile drags where the engine allows | External drops may remain |
| Deep links and intents | Route by origin; default is ask. Never auto-pick a profile without a stored rule | A wrong rule opens the wrong account |

### Crash coupling

| Platform | Renderer crash | Browser-side crash | Containment option |
| --- | --- | --- | --- |
| Windows, shared folder | Affects the frames it hosts; reload | All profiles lose their views; rebuild environment and restore | Separate user data folder for a chosen profile, at the cost of a process group (after v1) |
| Android | One profile, since each has its own renderer | The whole app | None without one process per profile |

### Capability downgrade

Check support on every start and on provider update. If profiles exist but support is gone, enter **locked mode**: open nothing, explain why, and offer (1) update the WebView provider, (2) restart mode with fresh sign-ins, (3) export configuration. Existing multi-profile data cannot be moved into restart-mode directories. Configuration export is app-owned, so it always works before anyone is stranded.

### Session restore (acceptance)

Kill the process with several views open, relaunch, and check: each view in its original profile, correct URL, no view created for a pending-delete profile, and no write to the Default profile.

### Delete and quotas

- Windows: Profile.Delete closes that profile’s views; disk removal can finish later. Verify on next start.
- Android: queued delete at next start, and removal may still be asynchronous.
- Neither is secure erasure. Flash storage and the platform APIs give no overwrite guarantee; rely on device encryption and say so in the delete dialog.
- Measure profile size where the platform exposes it (a folder walk on Windows; storage usage APIs on Android, which are partial). Warn, never auto-delete.

### Export and import

**v1 exports configuration only:** profiles, identity, order, pinned sites, settings and routes, with a manifest hash per profile. No cookies or site data. Android offers no way to enumerate or export a profile’s storage, Windows cookies could be read only through a live view, and a file of session cookies is an account-takeover token. Users sign in again on a new device.

### Settings scope, OS affordances, diagnostics

- Per profile: search engine, homepage, permissions, download folder, zoom, keep-alive, identity. Shared: theme mode, shortcuts, view cap, routes, pinned sites, diagnostics opt-in.
- Windows taskbar: in one-window mode set the title and an overlay icon for the active profile. In side-by-side mode give each profile window its own AppUserModelID.
- Android recents: with deep links declared the NSH activity is singleTask, so v1 updates the task label and icon to the active profile. Separate per-profile entries need an extra document-mode activity with its own minimal chrome.
- Diagnostics: off by default, opt-in, versions and counts only. Never URLs, cookie names or profile labels.
- Play positioning: present profile separation as the product (work, personal, client, QA roles). Do not market it for running multiple accounts against a site’s rules. Store policy was not reviewed for this document.

## 6. Scaling complexity

N profiles, S pinned sites, L live views, V indexed tokens, R results, M observed health cells.

| Operation | Time | Space or note |
| --- | --- | --- |
| Startup registry load | O(N) | Ids, labels, order keys only |
| Rail, sheet, matrix render | O(viewport) | Virtualized rows; each matrix row virtualizes its columns |
| Search by word prefix | O(log V + R) | Multi-word queries also pay posting-list length; fuzzy search is excluded |
| Recency on use | O(1) amortized | Linked list plus map; journaled write, periodic compaction |
| Create, rename, reorder | O(log N) | Indexed uniqueness, golden-angle color, fractional order key |
| Switch to live view | O(1) |  |
| Eviction victim | O(1), worst O(L) when skipping exempt views |  |
| Health update after a page load | O(1) lookup by origin, per matching site | Never N x S |
| Health refresh for one profile | O(S) | Only when that profile is live or a visible cell asks |
| Attention dot | O(1) | Per-profile counter updated on health writes |
| Cookie expiry as time passes | O(log M) per transition | Min-heap of next expiry |
| Delete profile | O(S + profile bytes) |  |
| Config export and import | O(configuration bytes) |  |
| Disk |  | O(total profile bytes); health is sparse, at worst N x S rows |

Quadratic traps removed: all-pairs color or name comparison, matrix recomputation on open, per-profile thumbnails (none are kept), per-tile scans over sites, and profiles x sites loops.

As N grows, the rail shows what fits (pinned, then recent) plus an All profiles tile. Search-first becomes the default when the list is several screens long **and** the user mostly switches by search. Both come from layout and usage, not a profile count.

## 7. Leak test matrix (merge gate)

A local server provides set and probe pages. Three fixed profiles (A, B, Default) are enough, because isolation is a property of the mechanism, not of each user pair.

| Probe | A sets, A reads | B reads | Default reads |
| --- | --- | --- | --- |
| Cookie, localStorage, sessionStorage | present | absent | absent |
| IndexedDB, Cache Storage, service worker | present | absent | absent |
| HTTP cache (server hit count) | cached | refetched | refetched |
| Permission | granted | prompts | prompts |

Also: force a binding failure and assert that no view exists; kill and restore; delete then verify. Run on a Windows runner and an Android emulator for every pull request. The test pages carry their own script, so the product still injects none. Emulators do not replace the real-device spike.

Also probe what stock NSH fails or could fail: a logged-in download in A and in B (each sends its own cookie, Default unchanged), a popup (reads its opener’s profile), a view rebuilt after a renderer crash (same profile), window.nsh undefined, and a camera grant in A asked again in B.

## 8. Riskiest assumptions and spikes

| Platform | Riskiest assumption |
| --- | --- |
| Product | The owner’s target sites allow sign-in inside an embedded web view |
| Windows | An NSH patch can bind profiles while keeping input and layering intact |
| Android | Target low-end phones support MULTI\_PROFILE and can afford a renderer per live profile |
| MD3 | NSH can take a runtime-generated token set from Rust and stay smooth |

The NSH source check for hidden profile hooks is **done**: none at v0.11.0, and none found on main (commit c6df42c, 24 December).

### Verdict B: microG sign-in without impersonation

**The phone side does not block it; Google’s side is unproven. Treat it as a long shot that Spike 0b settles.** Read in source: upstream microG (GmsCore 998388e) and Morphe’s MicroG-RE (6253f1e).

- Both check the caller’s real package name against its process and send it, with its real signing certificate, to Google for a weblogin: token. Neither keeps an allow-list of apps; the gate on the phone is the user’s consent screen.
- Whether Google returns a sign-in URL to an app it does not know cannot be read from source. The one working example found (a [patch for ArchiveTune](https://github.com/timtkdb/archivetune-microg-patches)) poses as YouTube Music, which suggests, but does not prove, that it had to.
- MicroG-RE installs as app.revanced.android.gms with account type app.revanced, so it sits beside Google Play services. Upstream microG uses Google’s package and account type (com.google), so it needs a phone without Google Play services.
- Both have impersonation paths (override extras; MicroG-RE also reads manifest entries). The shell uses neither.
- Upstream wraps its consent-screen intents in a way MicroG-RE does not (my inference: hardening not yet merged).

Risks: the shell holds a full Google web session; the returned URL is a credential, so never log or store it; Google may challenge or lock an account that signs in this way, so use a throwaway; a server change can end the route at any time. “Sign in with Google” on other sites is a separate question and is probably still blocked.

Latency figures below are proposed pass lines for the owner to confirm, not product limits.

| Spike | Timebox | Do | Pass | Fail means |
| --- | --- | --- | --- | --- |
| 0. Sign-in reality | 1 day | Sign in to Site-1 to Site-N in bare web views with default user agents | Every must-have site works and stays signed in after a restart | Narrow the site promise or stop |
| 0b. microG (Android) | Half day, only if a Google sign-in fails in 0 | Request a weblogin: token as the shell itself, load it in profile A | URL issued, signed in in A only, survives restart | Drop the route |
| 1. Windows | 5 days (was 3) | Bind profiles, run probes, size the whole patch | Probes isolated, fails closed, warm p95 at most 100 ms, cold at most 1 s | Own host, or option E |
| 2. Android | 4 days | Patch WebBox in the fork on a low-end phone | Probes isolated, warm p95 at most 150 ms, cold at most 2.5 s, restart switch at most 4 s | Raise minimum spec, restart mode, or option E |
| 3. MD3 | 4 days (was 3) | Tokens, runtime theme, 10,000 profiles, TSX comparison | Correct on both, no restart to retheme, holds refresh rate | TSX shell if verdict A holds, or option E |

**Isolation proof:** the section 7 probes with positive controls, plus inspecting that each profile produces separate engine data.

**RAM measurement:** record Windows private bytes across the process group, and Android app plus renderer memory with adb dumpsys meminfo, at 1, 2, then doubling profiles until pressure. Pass: the policy evicts before the OS kills the app, with no OOM kill in 30 minutes of random switching.

## 9. Phased build order

| Phase | Work | Exit criteria |
| --- | --- | --- |
| 0 | Spikes 0 to 3, pin NSH tag | Written go or no-go per spike |
| 1 | Core crate: registry, search, ordering, budget, health model | Property tests pass; benchmarks match section 6 at large N |
| 2 | Both engine hosts and the leak matrix | AC1 to AC6 and AC8 green as a merge gate |
| 3 | Lifecycle: budget, suspend, evict, restore | AC7 green; low-memory soak passes |
| 4 | Shell UI: desktop rail and palette, Android sheet, identity strip, clue cards | Switch paths meet latency lines; accessibility check passes |
| 5 | Health matrix, routing, downloads | States verified against controlled cookies |
| 6 | Export and import, delete, locked mode | AC9 green; restore on a clean device |
| 7 | Release: allowBackup off, data safety form, target API, signing | Internal testing track and signed Windows package |

### Verdict C: upstream and fork rule

Contribution order:

1. Now: fix the web view docs, which still say child window on main (bf73cddd2) while the code composites. A small fix, sent as a pull request.
2. After Spike 1: at most one issue, asking for native-component extension points with full pointer and drag input on a composed surface. NSH’s guide prefers improving what nshm modules can do over adding to NSH, and this could later take the Windows web view out of the fork. New API needs a maintainer to agree on an issue first, so write no code before that.
3. Do not propose per-view profiles (declined) or changes to popup and permission behaviour, which follow NSH’s own design.

Ordinary bugs you hit go upstream as normal pull requests; NSH needs no prior issue for bug fixes.

Fork rule:

- Pin a release tag (v0.11.0 now). Never track main or nightly.
- One commit per concern: profile binding, handle, popups, bridge, permissions, downloads. Keep logic in new files and hunks in NSH files small; no reformatting.
- Rebase to the latest release every 4 weeks, sooner only for a security fix or a blocking bug. Releases have come about weekly (9, 16 and 23 December), and on 24 December main was already 186 commits past v0.11.0, 4 of them touching the web view files.
- A rebase lands only with the leak matrix green on both platforms.
- Record the patch size after Spike 1. If it grows by half, or two rebases in a row each take over a day, reconsider option E.

## 10. Decisions and open questions

| # | Topic | Status |
| --- | --- | --- |
| 1 | Layout | Final: one visible profile; the others show clue cards with per-site health. No screenshots |
| 2 | Sync | Final: after the core is stable. Stable IDs and updated_at now; never sync cookies or site data |
| 3 | Extensions | Final: none. Build features into the app behind toggles, later |
| 4 | Shell language | Final: lean pure NSH in Rust; hybrid TSX only if verdict A holds. **Confirm its numbers** |
| 5 | Old Android | Final: FOSS, older versions later. **Confirm floor:** API 29 with restart fallback, API 28 later |
| 6 | Tabs | Final: none in v1. One view per profile; site pills switch it. Saves memory and complexity on low-end devices |
| 7 | Sign-in routes | Final: standard first (Spike 0); microG only in 0b, with no impersonation and no faked user agent |
| 8 | NSH fork | Final: minimal Windows patch on a pinned tag, contribute where it fits. **Open: Android patch too** |

Still needed from the owner: the list at the end of the spike plan. Must-have sites go in a local config file, never into chat.

## Sources and what was not verified

- NSH source and docs at tag v0.11.0: [github.com/longbridge/nsh](https://github.com/longbridge/nsh)
- [WebView2 multiple profiles](https://learn.microsoft.com/microsoft-edge/webview2/concepts/multi-profile-support) and [process model](https://learn.microsoft.com/microsoft-edge/webview2/concepts/process-model)
- [ProfileStore](https://developer.android.com/reference/androidx/webkit/ProfileStore), [Profile](https://developer.android.com/reference/kotlin/androidx/webkit/Profile), [CookieManagerCompat](https://developer.android.com/reference/androidx/webkit/CookieManagerCompat)
- [WebView renderer README (Chromium)](https://chromium.googlesource.com/chromium/src/+/9df9600db8cdc8196f6455d47c036bc310f7ef41/android_webview/renderer/README.md)
- [Google: OAuth in embedded webviews](https://developers.googleblog.com/2021/06/upcoming-security-changes-to-googles-oauth-2.0-authorization-endpoint.html)
- [Tauri data\_directory platform support](https://github.com/tauri-apps/tauri/commit/59089723fc20d66f3f305f2008adeb279bf87462)
- [Chrome ends updates for Android 8 and 9](https://www.androidauthority.com/chrome-dropping-support-android-8-9-3571442)

- NSH main at c6df42c, [issue 1388](https://github.com/longbridge/nsh/issues/1388), and the [ArchiveTune microG patches](https://github.com/timtkdb/archivetune-microg-patches), read on 24 December 2026

- [microG GmsCore](https://github.com/microg/GmsCore) 998388e, [MicroG-RE](https://github.com/MorpheApp/MicroG-RE) 6253f1e, and NSH main bf73cddd2 with its CONTRIBUTING.md, read on 24 December 2026

From general platform knowledge, not rechecked: TrySuspend and memory target behavior, Profile.Delete, setDataDirectorySuffix API level, trim-memory changes, Android renderer memory visibility, Android WebView’s lack of extensions, and the Electron and CEF platform support. Option ratings in section 2 are judgment, not measurement. Whether Google blocks ordinary sign-in in WebView2 is unsettled.
