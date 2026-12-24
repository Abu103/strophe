# Spike 3 result: MD3 and runtime tokens

Date:
Harness commit:
NSH commit (expected pinned v0.11.0, commit 02c8f4f, plus patch commits):
Engine versions (Windows WebView2 Runtime, Android WebView and provider package):
Device class (Windows machine; real low-end phone or emulator):
Color utility pinned version:
TSX interface can call the Rust core (yes / no / not attempted):

## Pass table

| Pass line | Target | Measured | Met |
| --- | --- | --- | --- |
| Token port | MD3 and shadcn token names correct on both platforms | | |
| Runtime retheme | seed changed from Rust while running; rethemes without restart | | |
| Frame time | 10,000 synthetic profiles: 95% of frames within one refresh interval while scrolling and searching | | |
| Clue cards | engine title and URL changes feed clue cards | | |
| Ready bottom sheet | checked during this spike and recorded | | |
| Shell verdict A | Rust shell kept, or twin built and verdict A measured against the proposed line | | |

## Rust and TSX table

| Measure | Method | Rust shell | TSX shell | Delta | Proposed line met (yes / no) |
| --- | --- | --- | --- | --- | --- |
| Cold start to first shell frame | Process killed each time, median of 20 | | | | at most +10% and at most +150 ms |
| Idle memory, no web view | 30 s after start, Android PSS or Windows private bytes, median of 5 | | | | at most +10% and at most +15 MB |

## Observations

Frame time p50 / p95 / max and refresh interval:
Bottom sheet finding:
Any surprise:

## Decision

Decision: GO / NO-GO / GO WITH CHANGES

Exit taken if not GO (TSX shell if verdict A holds, otherwise option E):

Surprises, and design doc sections to change:
