#!/usr/bin/env python3
"""Strophe leak-probe server: Python 3 standard library only.

Serves the main origin (default 127.0.0.1:8750) and a second origin
(default 127.0.0.1:8751) for popups and redirects. Every endpoint from
Spike_plan.md section 2 is implemented:

  /set?run&slot          write a random value to every store + register a service worker
  /probe?run&slot        read every store and report
  /cache/{run}           Cache-Control: max-age=3600 + server hit counter
  /cookie/set            set an HttpOnly cookie
  /cookie/echo           record and echo the cookies the server receives
  /download              needs the login cookie; returns an attachment + Set-Cookie
  /popup                 window.open and target=_blank pages that report their stores
  /perm                  ask for camera and microphone and report the outcome
  /bridge                report typeof window.nsh
  /report, /results      collect JSON reports; show a JSON verdict per slot

Slots are A, B and Default. A probe that errors is a fail, never "absent".
A failed positive control in A voids the run. Nothing here changes a user
agent, hides automation, or talks to any external host.
"""

from __future__ import annotations

import argparse
import html
import json
import os
import re
import secrets
import sys
import threading
import traceback
from datetime import datetime, timezone
from http.cookies import SimpleCookie
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, unquote, urlparse

SLOTS = ("A", "B", "Default")
RUN_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9_-]{0,63}$")
STORES = (
    "scriptCookie",
    "httpOnly",
    "localStorage",
    "sessionStorage",
    "indexedDB",
    "cacheStorage",
    "serviceWorker",
)
# Stores a new window in the same profile must see. sessionStorage is per view
# (and target=_blank with rel=noopener starts empty), so it is not graded here.
POPUP_STORES = ("scriptCookie", "localStorage", "indexedDB", "cacheStorage")
MAX_BODY_BYTES = 1024 * 1024


def utcnow() -> str:
    return datetime.now(timezone.utc).isoformat(timespec="seconds").replace("+00:00", "Z")


def cookie_name(kind: str, run: str) -> str:
    return "probe_" + kind + "_" + run


class RequestError(Exception):
    def __init__(self, status: int, message: str):
        super().__init__(message)
        self.status = status
        self.message = message


def validate_run(value):
    if not isinstance(value, str) or not RUN_RE.match(value):
        raise RequestError(400, "run must match [A-Za-z0-9][A-Za-z0-9_-]{0,63}")
    return value


def validate_slot(value):
    if value not in SLOTS:
        raise RequestError(400, "slot must be one of A, B, Default")
    return value


class ProbeState:
    """All run state. Guarded by a re-entrant lock; optional JSON persistence."""

    def __init__(self, state_file=None):
        self.lock = threading.RLock()
        self.runs = {}
        self.state_file = state_file
        if state_file and os.path.exists(state_file):
            try:
                with open(state_file, "r", encoding="utf-8") as fh:
                    loaded = json.load(fh)
                if isinstance(loaded, dict) and isinstance(loaded.get("runs"), dict):
                    self.runs = loaded["runs"]
            except Exception as exc:  # corrupt state is reported, not hidden
                sys.stderr.write("[probe] could not load state file: %s\n" % exc)

    def _persist(self):
        if not self.state_file:
            return
        directory = os.path.dirname(os.path.abspath(self.state_file))
        os.makedirs(directory, exist_ok=True)
        tmp = self.state_file + ".tmp"
        with open(tmp, "w", encoding="utf-8") as fh:
            json.dump({"runs": self.runs}, fh, indent=2, sort_keys=True)
        os.replace(tmp, self.state_file)

    def ensure_run(self, run):
        rs = self.runs.get(run)
        if rs is None:
            rs = {
                "created_at": utcnow(),
                "slots": {},
                "cache_hits": {"total": 0, "by_slot": {}},
                "reports": [],
                "downloads": [],
            }
            self.runs[run] = rs
        for slot in SLOTS:
            rs["slots"].setdefault(
                slot,
                {
                    "set": False,
                    "set_at": None,
                    "value": None,
                    "probe": None,
                    "probe_at": None,
                    "cookie_echo": None,
                    "cookie_echo_at": None,
                },
            )
        return rs

    def set_slot(self, run, slot):
        with self.lock:
            rs = self.ensure_run(run)
            entry = rs["slots"][slot]
            if entry.get("set") and entry.get("value"):
                # Keep the value stable if the page reloads to become service-worker controlled.
                return entry["value"]
            value = secrets.token_hex(12)
            rs["event_seq"] = int(rs.get("event_seq", 0)) + 1
            entry["set"] = True
            entry["set_at"] = utcnow()
            entry["set_seq"] = rs["event_seq"]
            entry["value"] = value
            entry["probe"] = None
            entry["probe_at"] = None
            self._persist()
            return value

    def record_probe(self, run, slot, result):
        with self.lock:
            rs = self.ensure_run(run)
            rs["event_seq"] = int(rs.get("event_seq", 0)) + 1
            entry = rs["slots"][slot]
            entry["probe"] = result
            entry["probe_at"] = utcnow()
            entry["probe_order"] = rs["event_seq"]
            entry["probe_seq"] = int(entry.get("probe_seq", 0)) + 1
            self._persist()

    def record_echo(self, run, slot, cookies):
        with self.lock:
            rs = self.ensure_run(run)
            entry = rs["slots"][slot]
            entry["cookie_echo"] = cookies
            entry["cookie_echo_at"] = utcnow()
            self._persist()

    def record_report(self, run, report):
        with self.lock:
            rs = self.ensure_run(run)
            report["received_at"] = utcnow()
            report["id"] = secrets.token_hex(6)
            rs["reports"].append(report)
            self._persist()
            return report["id"]

    def record_cache_hit(self, run, slot):
        with self.lock:
            rs = self.ensure_run(run)
            rs["cache_hits"]["total"] = int(rs["cache_hits"].get("total", 0)) + 1
            by_slot = rs["cache_hits"].setdefault("by_slot", {})
            key = slot if slot in SLOTS else "unattributed"
            by_slot[key] = int(by_slot.get(key, 0)) + 1
            self._persist()
            return rs["cache_hits"]["total"]

    def record_download(self, run, slot, authorized, cookie_names, set_cookie):
        with self.lock:
            rs = self.ensure_run(run)
            rs["downloads"].append(
                {
                    "at": utcnow(),
                    "slot": slot,
                    "authorized": bool(authorized),
                    "cookie_names_seen": sorted(cookie_names),
                    "set_cookie": set_cookie,
                }
            )
            self._persist()

    def cookie_values(self, run, slot):
        with self.lock:
            rs = self.ensure_run(run)
            return rs["slots"][slot].get("value"), rs["slots"][slot].get("set")


def _state_of(stores, key):
    item = stores.get(key) if isinstance(stores, dict) else None
    if not isinstance(item, dict):
        return "error", None, "missing from probe result"
    state = item.get("state")
    if state not in ("present", "absent"):
        return "error", None, str(item.get("error") or item.get("detail") or "probe error")
    return state, item.get("value"), None


def compute_verdict(run_id, state_obj):
    """Build the per-slot JSON verdict from recorded sets, probes and reports."""
    with state_obj.lock:
        rs = state_obj.runs.get(run_id)
        if rs is None:
            return {
                "run": run_id,
                "found": False,
                "overall": "INCOMPLETE",
                "reasons": ["no run recorded yet"],
                "slots": {},
                "checks": [],
            }
        snapshot = json.loads(json.dumps(rs))

    checks = []
    reasons = []
    pending_reasons = []

    def add(name, slot, store, expected, observed, ok, detail="", graded=True, extra=None):
        item = {
            "name": name,
            "slot": slot,
            "store": store,
            "expected": expected,
            "observed": observed,
            "ok": ok,
            "graded": graded,
            "detail": detail,
        }
        if extra:
            item.update(extra)
        checks.append(item)
        return item

    slots_in = snapshot["slots"]
    a_set = bool(slots_in["A"].get("set"))
    b_set = bool(slots_in["B"].get("set"))
    b_set_order = slots_in["B"].get("set_seq")
    restored = any(
        isinstance(report, dict)
        and report.get("type") == "phase"
        and (report.get("payload") or {}).get("phase") == "restore"
        for report in snapshot.get("reports", [])
    )

    for slot in SLOTS:
        entry = slots_in[slot]
        probe = entry.get("probe")
        if not isinstance(probe, dict):
            pending_reasons.append("slot %s has not reported a probe yet" % slot)
            continue

        probe_at = entry.get("probe_at")
        stores = probe.get("stores")
        probe_error = probe.get("error")

        if probe_error or not isinstance(stores, dict) or not stores:
            observed = "error"
            detail = "probe reported error: %s" % (probe_error or "empty stores object")
            if entry.get("set"):
                expected = "present"
            else:
                expected = "absent"
            for store in STORES:
                add("store:%s:%s" % (slot, store), slot, store, expected, observed, False,
                    "probe error is a fail, not absent: " + detail)
            add("httpCache:%s" % slot, slot, "httpCache", "hit", "error", False,
                "probe error is a fail: " + detail)
            continue

        if entry.get("set"):
            expected_val = entry.get("value")
            for store in STORES:
                observed, value, err = _state_of(stores, store)
                if observed == "error":
                    add("store:%s:%s" % (slot, store), slot, store, "present+match", "error", False,
                        "probe error is a fail: %s" % err)
                    continue
                if store == "sessionStorage" and restored:
                    # sessionStorage is per view: it must be present in the
                    # first run (before the phase marker) and absent after the
                    # harness is killed and relaunched. An error is still FAIL.
                    if observed == "absent":
                        add("store:%s:%s" % (slot, store), slot, store, "absent", "absent", True,
                            "sessionStorage is per view; absent after relaunch is expected")
                    else:
                        add("store:%s:%s" % (slot, store), slot, store, "absent", observed, False,
                            "sessionStorage should not survive relaunch in a new view")
                    continue
                if observed == "absent":
                    add("store:%s:%s" % (slot, store), slot, store, "present+match", "absent", False,
                        "positive control: value missing for a slot that was set")
                    continue
                item = stores.get(store) or {}
                if store == "serviceWorker":
                    controlled = bool(item.get("controlled"))
                    value_ok = value == expected_val
                    ok = value_ok and controlled
                    add("store:%s:%s" % (slot, store), slot, store, "present+match+controlled", "present", ok,
                        "value_match=%s controlled=%s" % (value_ok, controlled), extra={"value_match": value_ok})
                else:
                    value_ok = value == expected_val
                    add("store:%s:%s" % (slot, store), slot, store, "present+match", "present", value_ok,
                        "value_match=%s" % value_ok, extra={"value_match": value_ok})
        else:
            for store in STORES:
                observed, _value, err = _state_of(stores, store)
                if observed == "error":
                    add("store:%s:%s" % (slot, store), slot, store, "absent", "error", False,
                        "probe error is a fail, not absent: %s" % err)
                elif observed == "present":
                    add("store:%s:%s" % (slot, store), slot, store, "absent", "present", False,
                        "value leaked into a slot that was never set")
                else:
                    add("store:%s:%s" % (slot, store), slot, store, "absent", "absent", True)

        # HTTP cache isolation: each probed slot must cause its own server hit.
        hits = int(snapshot["cache_hits"].get("by_slot", {}).get(slot, 0))
        add("httpCache:%s" % slot, slot, "httpCache", "server hit >= 1", "hits=%d" % hits, hits >= 1,
            "Cache-Control max-age=3600 response fetched twice by /probe" if hits >= 1
            else "no server hit for this slot: shared HTTP cache or probe did not fetch /cache")

    # A must still hold A's value after B is set and A is probed again.
    if b_set:
        a_entry = slots_in["A"]
        a_probe_order = a_entry.get("probe_order")
        a_ok = None
        if a_entry.get("probe") is not None and a_probe_order and b_set_order and a_probe_order > b_set_order:
            a_checks = [c for c in checks if c.get("slot") == "A" and c.get("graded") and c["name"].startswith("store:A:")]
            a_ok = bool(a_checks) and all(c["ok"] for c in a_checks)
            detail = "A probed after B was set; A keeps A's value" if a_ok else "A changed or failed after B was set"
            add("a_retains_after_b_set", "A", "all", "present+match", "present" if a_ok else "mismatch", a_ok, detail)
        else:
            add("a_retains_after_b_set", "A", "all", "present+match", "pending", None,
                "A has not been probed after B was set; re-probe A")
            pending_reasons.append("A must be probed again after B is set")

    # Popup reports inherit the opener slot's store values.
    for report in snapshot.get("reports", []):
        if report.get("type") != "popup":
            continue
        payload = report.get("payload") or {}
        slot = report.get("slot") or payload.get("slot") or "A"
        via = payload.get("via", "unknown")
        stores = payload.get("stores")
        entry = slots_in.get(slot, {})
        if not isinstance(stores, dict):
            add("popup:%s:%s" % (slot, via), slot, "popup", "stores reported", "error", False,
                "popup report missing stores")
            continue
        if entry.get("set"):
            expected_val = entry.get("value")
            mismatches = []
            for store in POPUP_STORES:
                observed, value, err = _state_of(stores, store)
                if observed != "present" or value != expected_val:
                    mismatches.append("%s=%s%s" % (store, observed, "" if not err else "(" + err + ")"))
            ok = not mismatches
            add("popup:%s:%s" % (slot, via), slot, "popup", "reads opener values", "present" if ok else "mismatch", ok,
                "popup inherited slot values" if ok else "mismatches: " + ", ".join(mismatches))
        else:
            leaked = []
            for store in POPUP_STORES:
                observed, _value, _err = _state_of(stores, store)
                if observed != "absent":
                    leaked.append("%s=%s" % (store, observed))
            ok = not leaked
            add("popup:%s:%s" % (slot, via), slot, "popup", "absent", "absent" if ok else "present", ok,
                "popup reports empty stores" if ok else "unexpected values: " + ", ".join(leaked))

    # Download attempts: a slot with login (set) must be authorised; unset slots must not be.
    for download in snapshot.get("downloads", []):
        slot = download.get("slot")
        if slot not in SLOTS:
            continue
        expected_auth = bool(slots_in[slot].get("set"))
        observed_auth = bool(download.get("authorized"))
        ok = expected_auth == observed_auth
        add("download:%s:%s" % (slot, download.get("at")), slot, "download",
            "authorized" if expected_auth else "unauthorized",
            "authorized" if observed_auth else "unauthorized", ok,
            "cookies seen: %s" % ", ".join(download.get("cookie_names_seen", [])))

    # Observations that are recorded and shown but do not decide the storage verdict.
    for report in snapshot.get("reports", []):
        rtype = report.get("type")
        slot = report.get("slot", "")
        payload = report.get("payload") or {}
        if rtype == "perm":
            outcome = payload.get("outcome", "error")
            add("observe:perm:%s" % slot, slot, "permission", "observed", outcome,
                True, "outcome=%s%s" % (outcome, (" error=" + str(payload.get("error_name"))) if payload.get("error_name") else ""),
                graded=False)
        elif rtype == "bridge":
            typeof_nsh = payload.get("typeof_nsh", "unknown")
            meets = typeof_nsh == "undefined"
            add("observe:bridge:%s" % slot, slot, "bridge", "typeof window.nsh == undefined",
                "typeof=%s" % typeof_nsh, meets, "window.nsh present" if not meets else "window.nsh absent",
                graded=False)
        elif rtype == "popup-open":
            blocked = bool(payload.get("blocked"))
            add("observe:popup-open:%s" % slot, slot, "popup", "opened", "blocked" if blocked else "opened",
                True, "via=%s" % payload.get("via", "unknown"), graded=False)
        elif rtype == "set":
            errors = payload.get("errors") or []
            if errors:
                add("observe:set:%s" % slot, slot, "set", "no errors", "error", False,
                    "; ".join(str(e) for e in errors), graded=False)

    # Per-slot status.
    slot_status = {}
    for slot in SLOTS:
        slot_checks = [c for c in checks if c.get("slot") == slot and c.get("graded")]
        observed_stores = {}
        probe = slots_in[slot].get("probe")
        if isinstance(probe, dict) and isinstance(probe.get("stores"), dict):
            for store in STORES:
                st, _val, err = _state_of(probe["stores"], store)
                observed_stores[store] = {"state": st, **({"error": err} if err else {})}
        if any(c["ok"] is False for c in slot_checks):
            status = "FAIL"
        elif probe is None or any(c["ok"] is None for c in slot_checks):
            status = "PENDING"
        elif not slot_checks:
            status = "PENDING"
        else:
            status = "PASS"
        slot_status[slot] = {
            "set": bool(slots_in[slot].get("set")),
            "set_at": slots_in[slot].get("set_at"),
            "probe_at": slots_in[slot].get("probe_at"),
            "probe_seq": int(slots_in[slot].get("probe_seq", 0)),
            "probed": probe is not None,
            "status": status,
            "stores": observed_stores,
            "cookie_echo_names": sorted((slots_in[slot].get("cookie_echo") or {}).keys()),
            "probe_error": probe.get("error") if isinstance(probe, dict) else None,
        }

    graded = [c for c in checks if c.get("graded")]
    failed = [c for c in graded if c["ok"] is False]
    pending = [c for c in graded if c["ok"] is None]
    if failed:
        overall = "FAIL"
        for c in failed:
            reasons.append("%s %s: expected %s, observed %s (%s)" % (
                c["slot"], c["name"], c["expected"], c["observed"], c["detail"]))
        if any(c.get("slot") == "A" and c["name"].startswith("store:A:") for c in failed):
            reasons.append("positive control in A failed: run is void")
    elif not a_set:
        overall = "INCOMPLETE"
        reasons.append("slot A has not been set")
        reasons.extend(pending_reasons)
    elif any(not slot_status[s]["probed"] for s in SLOTS):
        overall = "INCOMPLETE"
        for s in SLOTS:
            if not slot_status[s]["probed"]:
                reasons.append("slot %s has not reported a probe" % s)
    elif pending:
        overall = "INCOMPLETE"
        reasons.extend(pending_reasons)
    else:
        overall = "PASS"

    # De-duplicate reasons while keeping order.
    seen = set()
    unique_reasons = []
    for reason in reasons:
        if reason not in seen:
            seen.add(reason)
            unique_reasons.append(reason)

    return {
        "run": run_id,
        "found": True,
        "generated_at": utcnow(),
        "overall": overall,
        "positive_control": slot_status["A"]["status"],
        "reasons": unique_reasons,
        "slots": slot_status,
        "checks": checks,
        "cache_hits": snapshot["cache_hits"],
        "downloads": snapshot["downloads"],
        "report_count": len(snapshot.get("reports", [])),
    }


# ---------------------------------------------------------------------------
# HTML / JavaScript pages. Inline script belongs to the probe pages only.
# ---------------------------------------------------------------------------

def page(title, body_html, script=""):
    return """<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>%s</title>
<style>
body { font-family: system-ui, sans-serif; margin: 1.25rem; line-height: 1.4; }
pre { background: #f4f4f4; padding: 0.75rem; overflow: auto; white-space: pre-wrap; }
button, a.button { display: inline-block; padding: 0.5rem 0.9rem; margin: 0.25rem 0; cursor: pointer; }
table { border-collapse: collapse; }
th, td { border: 1px solid #999; padding: 0.3rem 0.5rem; text-align: left; }
</style>
</head>
<body>
<h1>%s</h1>
%s
<script>
%s
</script>
</body>
</html>
""" % (html.escape(title), html.escape(title), body_html, script)


CLIENT_JS = r"""
const RUN = __RUN__;
const SLOT = __SLOT__;
const COOKIE_SCRIPT = "probe_script_" + RUN;
const COOKIE_HTTP = "probe_http_" + RUN;
const COOKIE_LOGIN = "probe_login_" + RUN;
const LS_KEY = "probe:" + RUN;
const IDB_NAME = "probe-" + RUN;
const IDB_STORE = "kv";
const CACHE_NAME = "probe-cache-" + RUN;
const CACHE_ENTRY = "/__probe_cache_entry";

function readCookie(name) {
  const parts = document.cookie ? document.cookie.split(";") : [];
  for (const part of parts) {
    const idx = part.indexOf("=");
    const k = (idx >= 0 ? part.slice(0, idx) : part).trim();
    if (k === name) return decodeURIComponent(idx >= 0 ? part.slice(idx + 1).trim() : "");
  }
  return null;
}

async function probeScriptCookie() {
  try {
    const v = readCookie(COOKIE_SCRIPT);
    return v === null ? {state: "absent"} : {state: "present", value: v};
  } catch (e) { return {state: "error", error: String(e)}; }
}

async function probeStorage(storage) {
  try {
    const v = storage.getItem(LS_KEY);
    return v === null ? {state: "absent"} : {state: "present", value: v};
  } catch (e) { return {state: "error", error: String(e)}; }
}

async function probeIndexedDB() {
  try {
    if (!window.indexedDB) return {state: "error", error: "indexedDB API unavailable"};
    if (typeof indexedDB.databases === "function") {
      const dbs = await indexedDB.databases();
      if (!dbs.some(d => d.name === IDB_NAME)) return {state: "absent"};
    }
    return await new Promise((resolve) => {
      let created = false;
      const req = indexedDB.open(IDB_NAME, 1);
      req.onupgradeneeded = () => { created = true; };
      req.onerror = () => resolve({state: "error", error: String(req.error || "open error")});
      req.onblocked = () => resolve({state: "error", error: "blocked"});
      req.onsuccess = () => {
        const db = req.result;
        if (created) { db.close(); resolve({state: "absent"}); return; }
        if (!db.objectStoreNames.contains(IDB_STORE)) { db.close(); resolve({state: "absent", note: "object store missing"}); return; }
        try {
          const tx = db.transaction(IDB_STORE, "readonly");
          const get = tx.objectStore(IDB_STORE).get("value");
          get.onerror = () => { db.close(); resolve({state: "error", error: String(get.error || "get error")}); };
          get.onsuccess = () => {
            db.close();
            resolve(get.result === undefined ? {state: "absent"} : {state: "present", value: get.result});
          };
        } catch (e) { db.close(); resolve({state: "error", error: String(e)}); }
      };
    });
  } catch (e) { return {state: "error", error: String(e)}; }
}

async function probeCacheStorage() {
  try {
    if (!window.caches) return {state: "error", error: "Cache Storage API unavailable"};
    const has = await caches.has(CACHE_NAME);
    if (!has) return {state: "absent"};
    const cache = await caches.open(CACHE_NAME);
    const resp = await cache.match(CACHE_ENTRY);
    if (!resp) return {state: "present", value: null, note: "cache exists but entry missing"};
    const v = await resp.text();
    return {state: "present", value: v};
  } catch (e) { return {state: "error", error: String(e)}; }
}

function swMatches(scriptURL) {
  try { return new URL(scriptURL).searchParams.get("run") === RUN; } catch (e) { return false; }
}

function swMessage(worker, msg, timeoutMs) {
  return new Promise((resolve) => {
    const channel = new MessageChannel();
    let done = false;
    const timer = setTimeout(() => { if (!done) { done = true; resolve({timeout: true}); } }, timeoutMs);
    channel.port1.onmessage = (ev) => {
      if (!done) { done = true; clearTimeout(timer); resolve(ev.data); }
    };
    try { worker.postMessage(msg, [channel.port2]); }
    catch (e) { clearTimeout(timer); resolve({error: String(e)}); }
  });
}

async function probeServiceWorker() {
  try {
    if (!("serviceWorker" in navigator)) return {state: "error", error: "serviceWorker API unavailable"};
    const regs = await navigator.serviceWorker.getRegistrations();
    const matching = regs.filter(r =>
      (r.active && swMatches(r.active.scriptURL)) ||
      (r.waiting && swMatches(r.waiting.scriptURL)) ||
      (r.installing && swMatches(r.installing.scriptURL)));
    const controlled = !!(navigator.serviceWorker.controller && swMatches(navigator.serviceWorker.controller.scriptURL));
    if (matching.length === 0) return {state: "absent", registration_count: regs.length, controlled: controlled};
    const reg = matching[0];
    const worker = reg.active || reg.waiting || reg.installing;
    let value = null;
    if (worker) {
      const reply = await swMessage(worker, {type: "probe-get-value"}, 1500);
      if (reply && Object.prototype.hasOwnProperty.call(reply, "value")) value = reply.value;
    }
    return {state: "present", value: value, controlled: controlled, registration_count: regs.length};
  } catch (e) { return {state: "error", error: String(e)}; }
}

async function probeHttpOnly() {
  try {
    const url = "/cookie/echo?run=" + encodeURIComponent(RUN) + "&slot=" + encodeURIComponent(SLOT);
    const res = await fetch(url, {credentials: "same-origin", cache: "no-store"});
    if (!res.ok) return {state: "error", error: "echo HTTP " + res.status};
    const data = await res.json();
    const v = data && data.received ? data.received[COOKIE_HTTP] : null;
    return (v === undefined || v === null) ? {state: "absent"} : {state: "present", value: v};
  } catch (e) { return {state: "error", error: String(e)}; }
}

async function probeHttpCache(doFetch) {
  if (!doFetch) return null;
  try {
    const statsUrl = "/stats?run=" + encodeURIComponent(RUN);
    const before = await (await fetch(statsUrl, {cache: "no-store"})).json();
    const url = "/cache/" + encodeURIComponent(RUN);
    const r1 = await fetch(url, {cache: "default", headers: {"X-Probe-Slot": SLOT}, credentials: "same-origin"});
    const t1 = await r1.text();
    const r2 = await fetch(url, {cache: "default", headers: {"X-Probe-Slot": SLOT}, credentials: "same-origin"});
    const t2 = await r2.text();
    const after = await (await fetch(statsUrl, {cache: "no-store"})).json();
    return {
      state: "ok",
      hits_delta: after.cache_hits.total - before.cache_hits.total,
      hits_total: after.cache_hits.total,
      hits_by_slot: after.cache_hits.by_slot,
      first_hit_header: r1.headers.get("X-Probe-Hit"),
      second_hit_header: r2.headers.get("X-Probe-Hit"),
      body1: t1,
      body2: t2
    };
  } catch (e) { return {state: "error", error: String(e)}; }
}

async function collectStores(options) {
  const opts = options || {};
  const out = {};
  out.scriptCookie = await probeScriptCookie();
  out.localStorage = await probeStorage(window.localStorage);
  out.sessionStorage = await probeStorage(window.sessionStorage);
  out.indexedDB = await probeIndexedDB();
  out.cacheStorage = await probeCacheStorage();
  out.serviceWorker = await probeServiceWorker();
  out.httpOnly = await probeHttpOnly();
  if (opts.httpCache) out.httpCache = await probeHttpCache(true);
  return out;
}

async function postJson(url, body, keepalive) {
  const res = await fetch(url, {
    method: "POST",
    headers: {"Content-Type": "application/json"},
    body: JSON.stringify(body),
    cache: "no-store",
    credentials: "same-origin",
    keepalive: !!keepalive
  });
  const text = await res.text();
  let json = null;
  try { json = JSON.parse(text); } catch (e) {}
  return {ok: res.ok, status: res.status, json: json, text: text};
}
"""


def client_js(run, slot):
    return (CLIENT_JS.replace("__RUN__", json.dumps(run)).replace("__SLOT__", json.dumps(slot)))


SET_JS = r"""
const PROBE_VALUE = __VALUE__;
const SW_URL = "/sw.js?run=" + encodeURIComponent(RUN) + "&slot=" + encodeURIComponent(SLOT) + "&value=" + encodeURIComponent(PROBE_VALUE);

function note(errors, name, e) {
  errors.push(name + ": " + String(e && e.message ? e.message : e));
}

async function writeIndexedDB() {
  return new Promise((resolve, reject) => {
    const req = indexedDB.open(IDB_NAME, 1);
    req.onupgradeneeded = () => {
      const db = req.result;
      if (!db.objectStoreNames.contains(IDB_STORE)) db.createObjectStore(IDB_STORE);
    };
    req.onerror = () => reject(req.error || new Error("open error"));
    req.onblocked = () => reject(new Error("blocked"));
    req.onsuccess = () => {
      const db = req.result;
      try {
        const tx = db.transaction(IDB_STORE, "readwrite");
        tx.objectStore(IDB_STORE).put(PROBE_VALUE, "value");
        tx.oncomplete = () => { db.close(); resolve(); };
        tx.onerror = () => { db.close(); reject(tx.error || new Error("tx error")); };
        tx.onabort = () => { db.close(); reject(tx.error || new Error("tx abort")); };
      } catch (e) { db.close(); reject(e); }
    };
  });
}

async function runSet() {
  const errors = [];
  try {
    document.cookie = COOKIE_SCRIPT + "=" + encodeURIComponent(PROBE_VALUE) + "; path=/; max-age=3600; SameSite=Lax";
  } catch (e) { note(errors, "scriptCookie", e); }
  try { localStorage.setItem(LS_KEY, PROBE_VALUE); } catch (e) { note(errors, "localStorage", e); }
  try { sessionStorage.setItem(LS_KEY, PROBE_VALUE); } catch (e) { note(errors, "sessionStorage", e); }
  try { await writeIndexedDB(); } catch (e) { note(errors, "indexedDB", e); }
  try {
    const cache = await caches.open(CACHE_NAME);
    await cache.put(CACHE_ENTRY, new Response(PROBE_VALUE, {headers: {"Content-Type": "text/plain"}}));
  } catch (e) { note(errors, "cacheStorage", e); }
  try {
    if (!("serviceWorker" in navigator)) throw new Error("serviceWorker API unavailable");
    await navigator.serviceWorker.register(SW_URL, {scope: "/"});
    await navigator.serviceWorker.ready;
    let controlled = !!navigator.serviceWorker.controller;
    for (let i = 0; i < 20 && !controlled; i++) {
      await new Promise(r => setTimeout(r, 100));
      controlled = !!navigator.serviceWorker.controller;
    }
    if (!controlled) {
      const u = new URL(location.href);
      if (u.searchParams.get("reloaded") !== "1") {
        u.searchParams.set("reloaded", "1");
        location.replace(u.toString());
        return;
      }
      errors.push("serviceWorker: page not controlled after reload");
    }
  } catch (e) { note(errors, "serviceWorker", e); }

  const status = {
    run: RUN, slot: SLOT, value: PROBE_VALUE, errors: errors,
    userAgent: navigator.userAgent, secureContext: window.isSecureContext
  };
  await postJson("/report", {type: "set", run: RUN, slot: SLOT, payload: status});
  const el = document.getElementById("set-status");
  el.textContent = JSON.stringify(status, null, 2);
  el.dataset.state = errors.length ? "error" : "done";
  document.title = errors.length ? "set-error" : "set-done";
}

runSet().catch(async (e) => {
  const payload = {run: RUN, slot: SLOT, value: PROBE_VALUE, errors: ["fatal: " + String(e && e.stack || e)]};
  try { await postJson("/report", {type: "set", run: RUN, slot: SLOT, payload: payload}); } catch (e2) {}
  const el = document.getElementById("set-status");
  el.textContent = JSON.stringify(payload, null, 2);
  el.dataset.state = "error";
  document.title = "set-error";
});
"""


PROBE_JS = r"""
let probePosted = false;

async function finishProbe(payload, title) {
  probePosted = true;
  let response = null;
  try {
    response = await postJson(
      "/probe?run=" + encodeURIComponent(RUN) + "&slot=" + encodeURIComponent(SLOT),
      payload
    );
  } catch (e) {
    response = {ok: false, text: String(e)};
  }
  const el = document.getElementById("probe-status");
  el.textContent = JSON.stringify({reported: response, payload: payload}, null, 2);
  el.dataset.state = title === "probe-done" ? "done" : "error";
  document.title = title;
}

window.addEventListener("error", (ev) => {
  if (probePosted) return;
  finishProbe({error: "window error: " + String(ev.message || ev.error), stores: {}, userAgent: navigator.userAgent}, "probe-error");
});

async function runProbe() {
  try {
    const stores = await collectStores({httpCache: true});
    const payload = {
      stores: stores,
      userAgent: navigator.userAgent,
      secureContext: window.isSecureContext,
      timestamp: new Date().toISOString()
    };
    await finishProbe(payload, "probe-done");
  } catch (e) {
    await finishProbe({error: String(e && e.stack || e), stores: {}, userAgent: navigator.userAgent}, "probe-error");
  }
}

runProbe();
"""


POPUP_JS = r"""
document.getElementById("open-window").addEventListener("click", async () => {
  const child = "/popup/child?run=" + encodeURIComponent(RUN) + "&slot=" + encodeURIComponent(SLOT) + "&via=window.open";
  let popup = null;
  try { popup = window.open(child, "_blank", "width=520,height=640"); }
  catch (e) { popup = null; }
  const blocked = !popup;
  try {
    await postJson("/report", {type: "popup-open", run: RUN, slot: SLOT, payload: {via: "window.open", blocked: blocked}});
  } catch (e) {}
  const status = document.getElementById("popup-status");
  status.textContent = blocked ? "window.open was blocked (returned null)" : "window.open opened the child page";
  status.dataset.state = blocked ? "blocked" : "opened";
});

document.getElementById("open-blank").addEventListener("click", async () => {
  try {
    await postJson("/report", {type: "popup-open", run: RUN, slot: SLOT, payload: {via: "target_blank", blocked: false}}, true);
  } catch (e) {}
});
"""


POPUP_CHILD_JS = r"""
async function runPopupChild() {
  const via = new URL(location.href).searchParams.get("via") || "unknown";
  try {
    const stores = await collectStores({httpCache: false});
    const payload = {
      via: via,
      hasOpener: !!window.opener,
      visibility: document.visibilityState,
      stores: stores,
      userAgent: navigator.userAgent,
      timestamp: new Date().toISOString()
    };
    await postJson("/report", {type: "popup", run: RUN, slot: SLOT, payload: payload});
    const el = document.getElementById("status");
    el.textContent = JSON.stringify(payload, null, 2);
    el.dataset.state = "done";
    document.title = "popup-done";
  } catch (e) {
    const payload = {via: via, error: String(e && e.stack || e), stores: {}};
    try { await postJson("/report", {type: "popup", run: RUN, slot: SLOT, payload: payload}); } catch (e2) {}
    const el = document.getElementById("status");
    el.textContent = JSON.stringify(payload, null, 2);
    el.dataset.state = "error";
    document.title = "popup-error";
  }
}
runPopupChild();
"""


PERM_JS = r"""
async function askPermission() {
  const out = {requested: ["camera", "microphone"]};
  try {
    if (!navigator.mediaDevices || !navigator.mediaDevices.getUserMedia) {
      throw new Error("mediaDevices.getUserMedia unavailable");
    }
    const stream = await navigator.mediaDevices.getUserMedia({video: true, audio: true});
    out.outcome = "granted";
    out.video_tracks = stream.getVideoTracks().length;
    out.audio_tracks = stream.getAudioTracks().length;
    stream.getTracks().forEach(t => t.stop());
  } catch (e) {
    out.outcome = (e && e.name === "NotAllowedError") ? "denied" : "error";
    out.error_name = e && e.name ? e.name : "Error";
    out.error_message = String(e && e.message ? e.message : e);
  }
  try {
    await postJson("/report", {type: "perm", run: RUN, slot: SLOT, payload: out});
  } catch (e) { out.report_error = String(e); }
  const el = document.getElementById("status");
  el.textContent = JSON.stringify(out, null, 2);
  el.dataset.state = out.outcome;
  document.title = "perm-" + out.outcome;
}
document.getElementById("ask").addEventListener("click", askPermission);
if (new URL(location.href).searchParams.get("auto") === "1") { askPermission(); }
"""


BRIDGE_JS = r"""
async function runBridge() {
  const type = typeof window.nsh;
  const payload = {
    typeof_nsh: type,
    present: type !== "undefined",
    has_postMessage: !!(window.nsh && typeof window.nsh.postMessage === "function"),
    userAgent: navigator.userAgent
  };
  try {
    await postJson("/report", {type: "bridge", run: RUN, slot: SLOT, payload: payload});
  } catch (e) { payload.report_error = String(e); }
  const el = document.getElementById("status");
  el.textContent = JSON.stringify(payload, null, 2);
  el.dataset.state = "done";
  document.title = "bridge-done";
}
runBridge();
"""


# ---------------------------------------------------------------------------
# HTTP handler
# ---------------------------------------------------------------------------

class ProbeHTTPServer(ThreadingHTTPServer):
    daemon_threads = True
    allow_reuse_address = True

    def __init__(self, server_address, handler_cls, state_obj):
        super().__init__(server_address, handler_cls)
        self.state = state_obj


class ProbeHandler(BaseHTTPRequestHandler):
    server_version = "StropheProbe/1.0"
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt, *args):
        sys.stderr.write("[probe] %s %s\n" % (self.address_string(), fmt % args))

    @property
    def state(self):
        return self.server.state

    def _send(self, status, body, content_type, extra_headers=None):
        if isinstance(body, str):
            body = body.encode("utf-8")
        extra = list(extra_headers or [])
        has_cache_control = any(name.lower() == "cache-control" for name, _ in extra)
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(body)))
        if not has_cache_control:
            self.send_header("Cache-Control", "no-store")
        self.send_header("X-Content-Type-Options", "nosniff")
        for name, value in extra:
            self.send_header(name, value)
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(body)

    def send_json(self, status, obj, extra_headers=None):
        body = json.dumps(obj, indent=2, sort_keys=True) + "\n"
        self._send(status, body, "application/json; charset=utf-8", extra_headers)

    def send_html(self, status, body, extra_headers=None):
        self._send(status, body, "text/html; charset=utf-8", extra_headers)

    def send_text(self, status, body, extra_headers=None):
        self._send(status, body, "text/plain; charset=utf-8", extra_headers)

    def read_json_body(self):
        try:
            length = int(self.headers.get("Content-Length", "0"))
        except ValueError:
            raise RequestError(400, "invalid Content-Length")
        if length < 0 or length > MAX_BODY_BYTES:
            raise RequestError(413, "request body too large")
        raw = self.rfile.read(length) if length else b""
        if not raw:
            return {}
        try:
            value = json.loads(raw.decode("utf-8"))
        except Exception as exc:
            raise RequestError(400, "invalid JSON: %s" % exc)
        if not isinstance(value, dict):
            raise RequestError(400, "JSON body must be an object")
        return value

    def parse_cookies(self):
        raw = self.headers.get("Cookie", "")
        jar = SimpleCookie()
        try:
            jar.load(raw)
        except Exception:
            return {}
        return {key: morsel.value for key, morsel in jar.items()}

    def query_params(self):
        parsed = urlparse(self.path)
        params = {k: v[-1] for k, v in parse_qs(parsed.query, keep_blank_values=True).items()}
        return parsed.path, params

    def require_run_slot(self, params):
        run = validate_run(params.get("run"))
        slot = validate_slot(params.get("slot"))
        return run, slot

    def do_GET(self):
        try:
            self.route_get()
        except RequestError as exc:
            if self._accepts_html():
                self.send_html(exc.status, page("Error", "<p>%s</p>" % html.escape(exc.message)))
            else:
                self.send_json(exc.status, {"ok": False, "error": exc.message})
        except Exception:
            traceback.print_exc()
            self.send_json(500, {"ok": False, "error": "internal server error"})

    def do_POST(self):
        try:
            self.route_post()
        except RequestError as exc:
            self.send_json(exc.status, {"ok": False, "error": exc.message})
        except Exception:
            traceback.print_exc()
            self.send_json(500, {"ok": False, "error": "internal server error"})

    def do_HEAD(self):
        try:
            self.route_get()
        except RequestError as exc:
            self._send(exc.status, b"", "text/plain; charset=utf-8")

    def _accepts_html(self):
        accept = self.headers.get("Accept", "")
        return "text/html" in accept

    # ---- GET routes ----

    def route_get(self):
        path, params = self.query_params()

        if path == "/":
            self.send_html(200, self.index_page())
            return
        if path == "/favicon.ico":
            self._send(204, b"", "image/x-icon")
            return
        if path == "/set":
            self.handle_set_page(params)
            return
        if path == "/probe":
            self.handle_probe_page(params)
            return
        if path.startswith("/cache/"):
            run = validate_run(unquote(path[len("/cache/"):]))
            self.handle_cache(run)
            return
        if path == "/sw.js":
            self.handle_sw()
            return
        if path == "/cookie/set":
            self.handle_cookie_set(params)
            return
        if path == "/cookie/echo":
            self.handle_cookie_echo(params)
            return
        if path == "/download":
            self.handle_download(params)
            return
        if path == "/popup":
            run, slot = self.require_run_slot(params)
            self.send_html(200, self.popup_page(run, slot, params.get("auto") == "1"))
            return
        if path == "/popup/child":
            run, slot = self.require_run_slot(params)
            self.send_html(200, self.popup_child_page(run, slot))
            return
        if path == "/perm":
            run, slot = self.require_run_slot(params)
            self.send_html(200, self.perm_page(run, slot))
            return
        if path == "/bridge":
            run, slot = self.require_run_slot(params)
            self.send_html(200, self.bridge_page(run, slot))
            return
        if path == "/stats":
            run = validate_run(params.get("run"))
            with self.state.lock:
                rs = self.state.runs.get(run)
                hits = json.loads(json.dumps(rs["cache_hits"])) if rs else {"total": 0, "by_slot": {}}
            self.send_json(200, {"ok": True, "run": run, "cache_hits": hits})
            return
        if path == "/report":
            run = params.get("run")
            with self.state.lock:
                if run:
                    validate_run(run)
                    rs = self.state.runs.get(run)
                    reports = json.loads(json.dumps(rs["reports"])) if rs else []
                else:
                    reports = {
                        rid: json.loads(json.dumps(rs["reports"]))
                        for rid, rs in self.state.runs.items()
                    }
            self.send_json(200, {"ok": True, "run": run, "reports": reports})
            return
        if path == "/results":
            self.handle_results(params)
            return
        self.send_json(404, {"ok": False, "error": "not found", "path": path})

    # ---- POST routes ----

    def route_post(self):
        path, params = self.query_params()
        if path == "/probe":
            run, slot = self.require_run_slot(params)
            body = self.read_json_body()
            self.state.record_probe(run, slot, body)
            verdict = compute_verdict(run, self.state)
            self.send_json(200, {"ok": True, "run": run, "slot": slot, "verdict": verdict})
            return
        if path == "/report":
            body = self.read_json_body()
            run = body.get("run") or params.get("run")
            run = validate_run(run)
            report_type = body.get("type")
            if not isinstance(report_type, str) or not report_type:
                raise RequestError(400, "report requires a string type")
            slot = body.get("slot")
            if slot is not None:
                slot = validate_slot(slot)
            payload = body.get("payload")
            if payload is None:
                payload = {}
            report = {"type": report_type, "slot": slot, "payload": payload}
            report_id = self.state.record_report(run, report)
            self.send_json(200, {"ok": True, "run": run, "id": report_id})
            return
        if path == "/cookie/set":
            # Allow either query or JSON body for convenience.
            body = self.read_json_body() if self.headers.get("Content-Length") else {}
            merged = dict(body)
            merged.update(params)
            run, slot = self.require_run_slot(merged)
            self.handle_cookie_set(merged, method="POST")
            return
        self.send_json(404, {"ok": False, "error": "not found", "path": path})

    # ---- Endpoint implementations ----

    def index_page(self):
        host = self.headers.get("Host", "127.0.0.1")
        body = """
<p>Strophe leak-probe server. Pick a run id and slot (A, B or Default).</p>
<ul>
<li><code>/set?run=RUN&amp;slot=A</code> writes a random value to every store and registers a service worker.</li>
<li><code>/probe?run=RUN&amp;slot=A</code> reads every store and posts the result.</li>
<li><code>/cache/RUN</code> cacheable response with server hit counting.</li>
<li><code>/cookie/set?run=RUN&amp;slot=A[&amp;login=1]</code>, <code>/cookie/echo?run=RUN&amp;slot=A</code></li>
<li><code>/download?run=RUN&amp;slot=A</code> needs the login cookie.</li>
<li><code>/popup?run=RUN&amp;slot=A</code>, <code>/perm?run=RUN&amp;slot=A</code>, <code>/bridge?run=RUN&amp;slot=A</code></li>
<li><code>/report</code> (POST JSON), <code>/results?run=RUN</code> (JSON verdict; add <code>format=html</code> for a table).</li>
<li><code>/stats?run=RUN</code> cache hit counter.</li>
</ul>
<p>Current host header: <code>%s</code>. Main port 8750 and second port 8751 share this state and serve the same routes.</p>
""" % html.escape(host)
        return page("Strophe probe server", body)

    def handle_set_page(self, params):
        run, slot = self.require_run_slot(params)
        value = self.state.set_slot(run, slot)
        http_cookie = "%s=%s; HttpOnly; Path=/; Max-Age=3600; SameSite=Lax" % (
            cookie_name("http", run), value)
        login_cookie = "%s=%s; HttpOnly; Path=/; Max-Age=3600; SameSite=Lax" % (
            cookie_name("login", run), value)
        body = """
<p>Run <code>%s</code>, slot <code>%s</code>. Writing a fresh random value to every store.</p>
<p>Next: <a href="/probe?run=%s&amp;slot=%s">/probe?run=%s&amp;slot=%s</a> |
<a href="/results?run=%s&amp;format=html">results</a></p>
<pre id="set-status" data-state="pending">pending</pre>
""" % (html.escape(run), html.escape(slot), html.escape(run), html.escape(slot),
       html.escape(run), html.escape(slot), html.escape(run))
        script = client_js(run, slot) + SET_JS.replace("__VALUE__", json.dumps(value))
        self.send_html(200, page("Set run %s slot %s" % (run, slot), body, script),
                       extra_headers=[("Set-Cookie", http_cookie), ("Set-Cookie", login_cookie)])

    def handle_probe_page(self, params):
        run, slot = self.require_run_slot(params)
        body = """
<p>Run <code>%s</code>, slot <code>%s</code>. Reading every store and posting the report.</p>
<p><a href="/results?run=%s&amp;format=html">results</a></p>
<pre id="probe-status" data-state="pending">pending</pre>
""" % (html.escape(run), html.escape(slot), html.escape(run))
        script = client_js(run, slot) + PROBE_JS
        self.send_html(200, page("Probe run %s slot %s" % (run, slot), body, script))

    def handle_cache(self, run):
        slot_header = self.headers.get("X-Probe-Slot", "")
        slot = slot_header if slot_header in SLOTS else "unattributed"
        hit = self.state.record_cache_hit(run, slot)
        body = "run=%s hit=%d\n" % (run, hit)
        self._send(
            200,
            body,
            "text/plain; charset=utf-8",
            extra_headers=[
                ("Cache-Control", "public, max-age=3600"),
                ("X-Probe-Hit", str(hit)),
                ("X-Probe-Run", run),
            ],
        )

    def handle_sw(self):
        script = r"""
const params = new URL(self.location.href).searchParams;
const run = params.get("run") || "";
const value = params.get("value") || "";

self.addEventListener("install", () => {
  self.skipWaiting();
});

self.addEventListener("activate", (event) => {
  event.waitUntil(self.clients.claim());
});

self.addEventListener("message", (event) => {
  if (event.data && event.data.type === "probe-get-value") {
    const port = event.ports && event.ports[0];
    if (port) port.postMessage({run: run, value: value});
  }
});
"""
        self._send(
            200,
            script,
            "application/javascript; charset=utf-8",
            extra_headers=[
                ("Cache-Control", "no-store"),
                ("Service-Worker-Allowed", "/"),
            ],
        )

    def handle_cookie_set(self, params, method="GET"):
        run, slot = self.require_run_slot(params)
        with self.state.lock:
            rs = self.state.ensure_run(run)
            entry = rs["slots"][slot]
            if entry.get("set") and entry.get("value"):
                value = entry["value"]
            else:
                value = secrets.token_hex(12)
                entry["value"] = value  # not marked set; this is just the cookie value
            self.state._persist()
        login = str(params.get("login", "")).lower() in ("1", "true", "yes")
        headers = [(
            "Set-Cookie",
            "%s=%s; HttpOnly; Path=/; Max-Age=3600; SameSite=Lax" % (cookie_name("http", run), value),
        )]
        if login:
            headers.append((
                "Set-Cookie",
                "%s=%s; HttpOnly; Path=/; Max-Age=3600; SameSite=Lax" % (cookie_name("login", run), value),
            ))
        received = self.parse_cookies()
        self.send_json(200, {
            "ok": True,
            "run": run,
            "slot": slot,
            "method": method,
            "set_cookies": [cookie_name("http", run)] + ([cookie_name("login", run)] if login else []),
            "http_only": True,
            "login_cookie_set": login,
            "received_before_set": received,
        }, extra_headers=headers)

    def handle_cookie_echo(self, params):
        run, slot = self.require_run_slot(params)
        received = self.parse_cookies()
        self.state.record_echo(run, slot, received)
        self.send_json(200, {"ok": True, "run": run, "slot": slot, "received": received})

    def handle_download(self, params):
        run, slot = self.require_run_slot(params)
        cookies = self.parse_cookies()
        login_name = cookie_name("login", run)
        dl_name = cookie_name("dl", run)
        with self.state.lock:
            rs = self.state.ensure_run(run)
            expected_value = rs["slots"][slot].get("value")
        login_value = cookies.get(login_name)
        authorized = bool(login_value) and (expected_value is None or login_value == expected_value)
        if not authorized:
            self.state.record_download(run, slot, False, list(cookies.keys()), None)
            self.send_text(
                401,
                "login cookie required: %s\n" % login_name,
                extra_headers=[("Content-Disposition", "inline; filename=\"login-required.txt\"")],
            )
            return
        dl_value = secrets.token_hex(12)
        self.state.record_download(run, slot, True, list(cookies.keys()), dl_name)
        extra = [
            ("Content-Disposition", "attachment; filename=\"probe-%s-%s.txt\"" % (run, slot)),
            ("Set-Cookie", "%s=%s; HttpOnly; Path=/; Max-Age=3600; SameSite=Lax" % (dl_name, dl_value)),
        ]
        self._send(200, "download ok run=%s slot=%s\n" % (run, slot), "text/plain; charset=utf-8", extra_headers=extra)

    def popup_page(self, run, slot, auto=False):
        child = "/popup/child?run=%s&slot=%s&via=target_blank" % (html.escape(run), html.escape(slot))
        body = """
<p>Run <code>%s</code>, slot <code>%s</code>. Open a child page two ways. Each child page reports its own stores to <code>/report</code> as type <code>popup</code>.</p>
<button id="open-window" type="button">Open window.open popup</button>
<a class="button" id="open-blank" href="%s" target="_blank" rel="noopener">Open target=_blank page</a>
<p id="popup-status" data-state="pending">pending</p>
<p>If the harness blocks new windows, both fail and the popup expectation is recorded as blocked.</p>
""" % (html.escape(run), html.escape(slot), child)
        script = client_js(run, slot) + POPUP_JS
        if auto:
            script += """
if (new URL(location.href).searchParams.get("auto") === "1") {
  document.getElementById("open-window").click();
  document.getElementById("open-blank").click();
}
"""
        return page("Popup run %s slot %s" % (run, slot), body, script)

    def popup_child_page(self, run, slot):
        body = """
<p>Popup child for run <code>%s</code>, slot <code>%s</code>. Reporting inherited stores.</p>
<pre id="status" data-state="pending">pending</pre>
""" % (html.escape(run), html.escape(slot))
        script = client_js(run, slot) + POPUP_CHILD_JS
        return page("Popup child %s %s" % (run, slot), body, script)

    def perm_page(self, run, slot):
        body = """
<p>Run <code>%s</code>, slot <code>%s</code>. Click the button to ask for camera and microphone. The outcome is posted as a <code>perm</code> report.</p>
<button id="ask" type="button">Ask camera and microphone</button>
<pre id="status" data-state="pending">pending</pre>
""" % (html.escape(run), html.escape(slot))
        script = client_js(run, slot) + PERM_JS
        return page("Permission run %s slot %s" % (run, slot), body, script)

    def bridge_page(self, run, slot):
        body = """
<p>Run <code>%s</code>, slot <code>%s</code>. Reporting <code>typeof window.nsh</code>.</p>
<pre id="status" data-state="pending">pending</pre>
""" % (html.escape(run), html.escape(slot))
        script = client_js(run, slot) + BRIDGE_JS
        return page("Bridge run %s slot %s" % (run, slot), body, script)

    def handle_results(self, params):
        run = params.get("run")
        want_html = params.get("format") == "html" or self._accepts_html()
        if not run:
            with self.state.lock:
                runs = sorted(self.state.runs.keys())
            if want_html:
                links = "".join('<li><a href="/results?run=%s&amp;format=html">%s</a></li>' % (
                    html.escape(r), html.escape(r)) for r in runs)
                self.send_html(200, page("Results", "<ul>%s</ul>" % (links or "<li>no runs yet</li>")))
            else:
                self.send_json(200, {"ok": True, "runs": runs})
            return
        validate_run(run)
        verdict = compute_verdict(run, self.state)
        if not want_html:
            self.send_json(200, verdict)
            return
        rows = []
        for slot in SLOTS:
            info = verdict.get("slots", {}).get(slot, {})
            store_cells = info.get("stores", {})
            for store in STORES:
                st = store_cells.get(store, {}).get("state", "-")
                rows.append("<tr><td>%s</td><td>%s</td><td>%s</td><td>%s</td></tr>" % (
                    html.escape(slot), html.escape(store), html.escape(str(st)),
                    html.escape(info.get("status", "-"))))
        check_rows = "".join(
            "<tr><td>%s</td><td>%s</td><td>%s</td><td>%s</td><td>%s</td><td>%s</td><td>%s</td></tr>" % (
                html.escape(str(c.get("slot"))), html.escape(str(c.get("name"))),
                html.escape(str(c.get("expected"))), html.escape(str(c.get("observed"))),
                html.escape(str(c.get("ok"))), html.escape("yes" if c.get("graded") else "no"),
                html.escape(str(c.get("detail", ""))))
            for c in verdict.get("checks", []))
        reasons = "".join("<li>%s</li>" % html.escape(r) for r in verdict.get("reasons", []))
        body = """
<p>Run <code>%s</code>: overall <strong>%s</strong>, positive control (A): <strong>%s</strong></p>
<ul>%s</ul>
<h2>Per-slot stores</h2>
<table><tr><th>Slot</th><th>Store</th><th>Observed</th><th>Slot status</th></tr>%s</table>
<h2>Checks</h2>
<table><tr><th>Slot</th><th>Check</th><th>Expected</th><th>Observed</th><th>OK</th><th>Graded</th><th>Detail</th></tr>%s</table>
<p>JSON: <a href="/results?run=%s">/results?run=%s</a></p>
""" % (html.escape(run), html.escape(str(verdict.get("overall"))),
       html.escape(str(verdict.get("positive_control"))), reasons or "<li>none</li>",
       "".join(rows), check_rows, html.escape(run), html.escape(run))
        self.send_html(200, page("Results run %s" % run, body))


def make_server(host, port, state_obj):
    return ProbeHTTPServer((host, port), ProbeHandler, state_obj)


def main(argv=None):
    parser = argparse.ArgumentParser(description="Strophe leak-probe server (stdlib only)")
    parser.add_argument("--host", default="127.0.0.1", help="bind host (default 127.0.0.1)")
    parser.add_argument("--main-port", type=int, default=8750, help="main origin port (default 8750)")
    parser.add_argument("--second-port", type=int, default=8751, help="second origin port (default 8751)")
    parser.add_argument("--state-file", default=None, help="optional JSON state file (gitignored state directory)")
    args = parser.parse_args(argv)

    if args.main_port == args.second_port:
        parser.error("main port and second port must differ")

    state_obj = ProbeState(args.state_file)
    servers = []
    threads = []
    try:
        for port in (args.main_port, args.second_port):
            srv = make_server(args.host, port, state_obj)
            servers.append(srv)
            t = threading.Thread(target=srv.serve_forever, name="probe-%d" % port, daemon=True)
            t.start()
            threads.append(t)
    except OSError as exc:
        for srv in servers:
            srv.shutdown()
            srv.server_close()
        sys.stderr.write("Could not bind probe server: %s\n" % exc)
        return 1

    sys.stderr.write(
        "Strophe probe server ready:\n"
        "  main origin:   http://localhost:%d\n"
        "  second origin: http://localhost:%d\n"
        "  bind:          %s\n"
        "Press Ctrl+C to stop.\n" % (args.main_port, args.second_port, args.host)
    )
    sys.stderr.flush()
    try:
        while True:
            for t in threads:
                t.join(0.5)
    except KeyboardInterrupt:
        sys.stderr.write("\nStopping probe server.\n")
    finally:
        for srv in servers:
            srv.shutdown()
            srv.server_close()
        for t in threads:
            t.join(timeout=2)
    return 0


if __name__ == "__main__":
    sys.exit(main())
