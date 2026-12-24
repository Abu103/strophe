# Spike 0 result: sign-in reality

Date: 24 December 2026
Harness commit: 7d25f1d6d666ef1f6e901b09f4c587726a4b032a
NSH commit (expected v0.11.0, commit 02c8f4f): 02c8f4fbae450c705340178e1ce34e49a44961c8 (Windows harness pins nsh crates 0.11.0)
Engine versions (Windows WebView2 Runtime, Android WebView and provider package): Windows WebView2 Runtime 159.0.4402.78; Android WebView 159.0.8154.107 (MULTI_PROFILE=true)
Device class (Windows machine; real low-end phone with RAM and Android version): Windows laptop with WebView2 Runtime; Samsung Galaxy A03 (SM-A035F), 2.5 GB RAM (MemTotal 2608792 kB), Android 13 (API 33), arm64-v8a
Owner run ids (optional):

## Pass table

| Pass line | Target | Measured | Met |
| --- | --- | --- | --- |
| Site-N Windows: signs in with new windows blocked, or with the second-view retry | signs in and survives kill + relaunch | Signed in by email link plus one-time verification code in blocked popup mode; process killed and relaunched, session still signed in | Met |
| Site-N Android: signs in with new windows blocked, or with the second-view retry | signs in and survives kill + relaunch | Signed in by email link plus one-time verification code in blocked popup mode; app force-stopped and cold relaunched, session still signed in | Met |
| Every must-have Site-N on each platform it needs | all pass lines met | 1 of 1 must-have site signed in and persisted across restart on both platforms | Met |

## Per-site observations (Site-N labels only)

| Site | Platform | Popup path needed (no / yes / not needed) | Sign-in method used | Signed in after kill + relaunch (yes / no) | Notes |
| --- | --- | --- | --- | --- | --- |
| Site-1 | windows | no | email link plus verification code | yes | Blocked popup mode; no popup or new window needed; harness loaded local config, one view, default user agent |
| Site-1 | android | no | email link plus verification code | yes | Blocked popup mode; MULTI_PROFILE=true; config read from app private storage; force-stop then cold launch still signed in |

Session cookie names that look like the signed-in state: recorded in `spike.local.json` only, never here.

Do not put URLs, account names, tokens, cookie values or screenshots in this file or in logs. A pass shows it works today, not that sites will keep allowing it.

## Decision

Decision: GO

Exit taken if not GO: none

Trigger for Spike 0b (any must-have site needing Google sign-in failed in Spike 0): no. Spike 0b is "not needed".

Surprises, and design doc sections to change: Sign-in completed without any popup or new window on both platforms for Site-1, so the second-view popup retry was not needed. The email flow required clicking the link in the inbox and entering the verification code shown into the harness on both platforms. On Android the phone keyguard and screen sleep interrupted scripted input until stay-awake and dismiss-keyguard were used; not a harness defect. On Windows the NSH window did not maximize but resize worked. No design doc change required from Spike 0.
