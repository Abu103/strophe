# Spike 2 result: Android

Date:
Harness commit:
NSH commit (expected pinned v0.11.0, commit 02c8f4f, plus patch commits):
Engine versions (Android WebView version and provider package):

## Device facts

| Fact | Value |
| --- | --- |
| Device model or emulator image | |
| Android version and API level | |
| ABI (32-bit or 64-bit) | |
| RAM | |
| WebView version and provider package | |
| MULTI_PROFILE supported at runtime (yes / no) | |
| Multi-process WebView state | |
| Concurrent profiles tested (yes / no) | |
| If MULTI_PROFILE is absent: steps 2, 7 and 8 only and note concurrent profiles untested | |

## Pass table

| Pass line | Target | Measured | Met |
| --- | --- | --- | --- |
| Isolation proof per storage type (design section 3) | every row isolated with positive control in A | | |
| Binding fails closed | forced failure creates no view | | |
| Warm switch latency | p95 at most 150 ms over 100 switches after one warm-up; camera check recorded | | |
| Cold switch latency | p95 at most 2.5 s over 100 switches after one warm-up; camera check recorded | | |
| Restart switch latency | p95 at most 4 s | | |
| Soak | 30 minutes random switching; app never killed; evictions and renderer kills counted | | |
| Downloads | profile cookie jar; works | | |
| Permissions | prompt per profile and origin; asked again in B | | |
| Renderer crash replacement | view rebuilds in the same profile | | |
| Fullscreen | still works | | |
| Engine-level proof | view profile name matches expectation and ProfileStore lists both | | |

## RAM curve

| Live views (1, 2, 4, 8, 16) | Run 1 PSS | Run 2 PSS | Run 3 PSS | Median | Marginal cost per view |
| --- | --- | --- | --- | --- | --- |
| 1 | | | | | |
| 2 | | | | | |
| 4 | | | | | |
| 8 | | | | | |
| 16 | | | | | |

## Observations

Leak-probe run ids:
Renderer crash and process kill results:
Soak eviction and renderer kill count; low-memory killer logcat hits:
Any surprise:

## Decision

Decision: GO / NO-GO / GO WITH CHANGES

Exit taken if not GO (raise minimum spec, ship restart mode, or option E):

Surprises, and design doc sections to change:
