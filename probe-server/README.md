# Probe server

Python 3 standard library only. No dependencies, no external network calls, no user-agent changes and no scripts injected into real sites. It serves the pages from `Spike_plan.md` section 2 and keeps all state in memory (optionally in a gitignored JSON file).

## Run

From the repository root:

```powershell
python probe-server/probe_server.py
```

Default ports: main origin `http://localhost:8750`, second origin `http://localhost:8751`. The server binds `127.0.0.1`.

Alternate ports or persistent state:

```powershell
python probe-server/probe_server.py --main-port 18750 --second-port 18751
python probe-server/probe_server.py --state-file probe-server/state/state.json
```

`probe-server/state/` and `*.state.json` are gitignored. Stop the server with Ctrl+C after the run.

On a real Android phone over adb, forward both ports from the device loopback to the host:

```powershell
adb reverse tcp:8750 tcp:8750
adb reverse tcp:8751 tcp:8751
```

Then open `http://localhost:8750` on the device. `localhost` counts as a secure context, so service workers and Cache Storage work. Only the Android test build allows cleartext to localhost.

## Endpoints

Run ids match `[A-Za-z0-9][A-Za-z0-9_-]{0,63}`. Slots are `A`, `B` and `Default`. Every run id should be new so old data cannot pass as fresh.

| Endpoint | What it does |
| --- | --- |
| `/set?run=...&slot=A` | Writes one random value per run/slot to script cookie, HttpOnly cookie (server `Set-Cookie`), localStorage, sessionStorage, IndexedDB, Cache Storage and a service worker registration. The page reports write errors to `/report`. |
| `/probe?run=...&slot=A` | Reads every store, fetches `/cache/{run}` twice for the HTTP cache check, echoes cookies to `/cookie/echo`, and POSTs the JSON result to `/probe?run=...&slot=A`. A probe error is posted as an error and graded FAIL, never "absent". |
| `/cache/{run}` | Returns `Cache-Control: public, max-age=3600`, increments the server hit counter and returns `X-Probe-Hit`. `X-Probe-Slot` on the request attributes the hit to a slot. `/stats?run=...` shows the counter as JSON. |
| `/cookie/set?run=...&slot=A[&login=1]` | Sets the HttpOnly `probe_http_<run>` cookie. `login=1` also sets the HttpOnly `probe_login_<run>` login cookie. |
| `/cookie/echo?run=...&slot=A` | Records the cookies the server actually received for that run/slot and returns them as JSON. HttpOnly cookies are visible here only if the browser sent them. |
| `/download?run=...&slot=A` | Requires the login cookie for the slot value. Without it: HTTP 401. With it: `Content-Disposition: attachment` plus `Set-Cookie: probe_dl_<run>` (HttpOnly). Attempts are recorded for the verdict. |
| `/popup?run=...&slot=A` | Page with a `window.open` button and a `target=_blank` link. Each child page at `/popup/child` reports its own stores to `/report` as type `popup`. Blocked new windows are recorded as `popup-open` with `blocked: true`. |
| `/perm?run=...&slot=A` | Button that asks for camera and microphone through `getUserMedia` and POSTs the outcome (`granted`, `denied` or `error`) to `/report` as type `perm`. Add `&auto=1` to ask on load. |
| `/bridge?run=...&slot=A` | Reports `typeof window.nsh` to `/report` as type `bridge`. |
| `/report` | POST JSON `{type, run, slot?, payload}` to collect a report; GET `/report?run=...` lists reports. |
| `/results?run=...` | JSON verdict per slot (overall, positive control, checks, reasons). Add `&format=html` for a table. |

`/sw.js` is the service worker script registered by `/set`. It only handles `skipWaiting`, `clients.claim` and a message asking for the run/value written into its script URL. It does not intercept fetches.

## Slot sequence

1. Probe `Default` with a new run id: every store absent.
2. Set `A`, probe `B` and `Default`: absent. Probe `A`: present (positive control).
3. Set `B`, probe `A`: still A's value.
4. Kill the process, relaunch, probe `A` and `B`: still present in their own slots.
5. Delete `A`, restart, probe `A` and `B`: A gone, B intact.

A failed positive control in `A` voids the run. Any probe error is a fail. Manual observations (permission prompt asked again in B, popup contents, `window.nsh`) stay written observations; the graded verdict covers stores, HTTP cache, A-after-B retention, download cookie separation and popup store inheritance.

## Smoke test

```powershell
python probe-server/smoke_test.py
```

Default alternate ports are 18750 and 18751. The script starts the real server as a subprocess, exercises every endpoint, prints the observed outputs, stops the server and exits non-zero on any mismatch. It also checks that an errored probe is graded FAIL.

## Safety rules

- Real site origins live only in `spike.local.json`; this server never needs them.
- Do not put real URLs, account names or cookie values in logs or result files. Probe values are throwaway random hex tokens.
- No user-agent changes, no anti-detection tricks, no scripts injected into real sites. The inline scripts here belong to the probe pages only.
