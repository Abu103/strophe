# Spike 0b result: microG

Date: 30 December 2026
Harness commit: not applicable (not run)
NSH commit (expected v0.11.0, commit 02c8f4f): 02c8f4fbae450c705340178e1ce34e49a44961c8
Engine versions (Android WebView and provider package): not applicable (not run)
Device class (phone or emulator, with or without Google Play services): not applicable (not run)
Triggering Site-N from Spike 0: none
microG build and version (MicroG-RE and/or upstream microG): not installed
Test APK package name and own key confirmed (yes / no): not applicable
No SPOOFED metadata, no override extras, no reused package identity (yes / no): not applicable

## Trigger check

Spike 0b is conditional. Its trigger is any must-have site needing Google sign-in that failed in Spike 0. Spike 0 recorded a GO on Windows and Android with Site-1 signing in by email link plus one-time verification code in blocked popup mode and no needed popup path (`results/0-result.md`). No must-have site needed Google sign-in, so the trigger did not fire and Spike 0b is not needed.

No microG build was installed, no throwaway account was used, and no APK was built for this spike.

## Pass table

Not run; not needed. No row is claimed as passed.

| Pass line | Target | Measured | Met |
| --- | --- | --- | --- |
| Step 3: getAuthToken with weblogin:continue and consent accepted | token request reaches consent; note whether the screen names this app | not run (trigger did not fire) | Not applicable |
| Step 4: result recorded | URL returned (yes or no, never the URL) or error | not run | Not applicable |
| Step 5 to 6: URL loaded in profile A | signed in in A, signed out in B and Default | not run | Not applicable |
| Step 6: relaunch | A still signed in after relaunch | not run | Not applicable |
| Step 7: fresh install, consent denied | no token | not run | Not applicable |
| Step 8: retry the failing Site-N flow in A | the Site-N that triggered the spike succeeds | not run | Not applicable |

## Builds tested

None.

## Decision

Decision: not needed (trigger did not fire).

Exit taken if not GO: none; Spike 0 remains GO and no site promise is narrowed by this spike.

Any override, spoofed identity or changed user agent is a fail. None was used.

Surprises, and design doc sections to change: none. If a later site needs Google sign-in and fails in Spike 0, rerun this spike from its template; do not enable popups, spoofed identity or a changed user agent as a substitute.
