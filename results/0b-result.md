# Spike 0b result: microG

Date:
Harness commit:
NSH commit (expected v0.11.0, commit 02c8f4f):
Engine versions (Android WebView and provider package):
Device class (phone or emulator, with or without Google Play services):
Triggering Site-N from Spike 0:
microG build and version (MicroG-RE and/or upstream microG):
Test APK package name and own key confirmed (yes / no):
No SPOOFED metadata, no override extras, no reused package identity (yes / no):

## Pass table

| Pass line | Target | Measured | Met |
| --- | --- | --- | --- |
| Step 3: getAuthToken with weblogin:continue and consent accepted | token request reaches consent; note whether the screen names this app | | |
| Step 4: result recorded | URL returned (yes or no, never the URL) or error | | |
| Step 5 to 6: URL loaded in profile A | signed in in A, signed out in B and Default | | |
| Step 6: relaunch | A still signed in after relaunch | | |
| Step 7: fresh install, consent denied | no token | | |
| Step 8: retry the failing Site-N flow in A | the Site-N that triggered the spike succeeds | | |

## Builds tested

| Build | Version | Device has Google Play services (yes / no) | Steps 3 to 6 result | Step 8 result |
| --- | --- | --- | --- | --- |
| MicroG-RE | | | | |
| Upstream microG | | | | |

## Decision

Decision: GO / NO-GO / GO WITH CHANGES

Exit taken if not GO:

Any override, spoofed identity or changed user agent is a fail.

Surprises, and design doc sections to change:
