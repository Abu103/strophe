# Spike 0 result: sign-in reality

Date:
Harness commit:
NSH commit (expected v0.11.0, commit 02c8f4f):
Engine versions (Windows WebView2 Runtime, Android WebView and provider package):
Device class (Windows machine; real low-end phone with RAM and Android version):
Owner run ids (optional):

## Pass table

| Pass line | Target | Measured | Met |
| --- | --- | --- | --- |
| Site-N Windows: signs in with new windows blocked, or with the second-view retry | signs in and survives kill + relaunch | | |
| Site-N Android: signs in with new windows blocked, or with the second-view retry | signs in and survives kill + relaunch | | |
| Every must-have Site-N on each platform it needs | all pass lines met | | |

## Per-site observations (Site-N labels only)

| Site | Platform | Popup path needed (no / yes / not needed) | Sign-in method used | Signed in after kill + relaunch (yes / no) | Notes |
| --- | --- | --- | --- | --- | --- |
| Site-1 | windows | | | | |
| Site-1 | android | | | | |

Session cookie names that look like the signed-in state: recorded in `spike.local.json` only, never here.

Do not put URLs, account names, tokens, cookie values or screenshots in this file or in logs. A pass shows it works today, not that sites will keep allowing it.

## Decision

Decision: GO / NO-GO / GO WITH CHANGES

Exit taken if not GO:

Trigger for Spike 0b (any must-have site needing Google sign-in failed in Spike 0): yes / no. If no, Spike 0b is "not needed".

Surprises, and design doc sections to change:
