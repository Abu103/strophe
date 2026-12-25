# Spike 1 result: Windows

Date:
Harness commit:
NSH commit (expected pinned v0.11.0, commit 02c8f4f, plus patch commits):
Engine versions (Windows build, WebView2 Runtime version):
Device class (Windows machine):
Baseline sample size, cold start and input checklist recorded (yes / no):

## Pass table

| Pass line | Target | Measured | Met |
| --- | --- | --- | --- |
| Isolation proof per storage type (design section 3) | every row isolated with positive control in A | | |
| Binding fails closed | forced failure creates no view | | |
| Input checklist | no regression: typing, IME, touch, pen if available, drag and drop, shortcuts while page has focus, dialogs over page, file picker, downloads, fullscreen, display-scale change | | |
| Warm switch latency | p95 at most 100 ms over 100 switches after one warm-up; camera check recorded | | |
| Cold switch latency | p95 at most 1 s over 100 switches after one warm-up; camera check recorded | | |
| Patch size | every patch item measured or estimated | | |
| Engine-level proof | ProfileName read back and distinct ProfilePath per profile | | |

## Patch table

| Item | Files | Lines | Done or estimated | Rebase risk |
| --- | --- | --- | --- | --- |
| Profile selection at controller creation | | | | |
| Web view handle access | | | | |
| Cookie health read API | | | | |
| Suspend and profile delete | | | | |
| NewWindowRequested popup handling | | | | |
| Remove window.nsh script bridge | | | | |
| Permission prompt per profile and origin | | | | |
| Current URL and title subscriptions | | | | |

## Observations

Automated evidence: `.github/workflows/spike1-ci.yml` job `windows-spike1`, artifact `spike1-windows-report` (verdicts `fail-closed.json`, `phase1.json`, `restore.json`). The harness "Default" slot is a third named profile (`S1_<run>_Default`) because the fork bans the engine Default profile name; the forced-failure phase checks that a request for `Default` creates no view. Popups use WebView2's own default popup window in the same profile; same-handler parity is an estimate in the patch table.

Leak-probe run ids:
Renderer crash and process kill results:
Latency p50 / p95 / max per case (warm, cold, restart) and camera comparison:
Any checklist regression or surprise:

## Decision

Decision: GO / NO-GO / GO WITH CHANGES

Exit taken if not GO (own host, or option E if the cause is NSH rather than the engine):

Surprises, and design doc sections to change:
