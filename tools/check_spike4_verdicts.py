#!/usr/bin/env python3
"""Fail unless the Spike 4 packaged Android runtime proof passed.

Reads the ProbeActivity logcat (SPIKE4_PROBE_VERDICT with fail-closed,
read-back and isolation checks), the NSH Rust AppActivity logcat
(SPIKE4_APP_START, SPIKE4_APP_ERROR, SPIKE4_APP_NAV, SPIKE4_APP_DONE) and,
when --server is given, fetches and saves the probe server verdicts for both
run ids. Any missing or failed verdict, read-back mismatch, unexpected view
navigation for a rejected profile, missing error for a rejected name, probe
error, or failed server check fails the run closed.
"""

from __future__ import annotations

import argparse
import json
import pathlib
import sys
import urllib.request

FAIL_CLOSED_CHECKS = (
    "default_name_rejected",
    "default_name_has_no_view",
    "empty_name_rejected",
    "null_name_rejected",
    "forced_readback_mismatch_rejected",
    "forced_readback_mismatch_has_no_view",
    "valid_binding_readback_ok",
    "profile_store_lists_valid",
    "slot_readback_ok",
    "profile_store_lists_both",
)

REJECTED_VIEWS = ("default", "empty", "null")


def trailing_json(line: str, tag: str):
    idx = line.find(tag)
    if idx < 0:
        return None
    rest = line[idx + len(tag):].strip()
    brace = rest.find("{")
    if brace < 0:
        return None
    try:
        obj, _ = json.JSONDecoder().raw_decode(rest[brace:])
        return obj
    except Exception:
        return None


def find_all(lines: list[str], tag: str) -> list[dict]:
    out = []
    for line in lines:
        value = trailing_json(line, tag)
        if isinstance(value, dict):
            out.append(value)
    return out


def load_lines(path: pathlib.Path) -> list[str]:
    if not path.is_file():
        return []
    return path.read_text(encoding="utf-8", errors="replace").splitlines()


def fetch_server(base: str, run: str) -> dict:
    url = f"{base.rstrip('/')}/results?run={run}"
    with urllib.request.urlopen(url, timeout=15) as response:
        return json.loads(response.read().decode("utf-8"))


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("results", help="results/spike4 directory")
    parser.add_argument("--server", default="", help="probe server base URL")
    args = parser.parse_args()

    folder = pathlib.Path(args.results)
    errors: list[str] = []

    probe_lines = load_lines(folder / "probe-logcat.txt")
    app_lines = load_lines(folder / "app-logcat.txt")

    probe_verdicts = find_all(probe_lines, "SPIKE4_PROBE_VERDICT")
    probe = probe_verdicts[-1] if probe_verdicts else None
    if not isinstance(probe, dict):
        errors.append("missing SPIKE4_PROBE_VERDICT in probe-logcat.txt")
        probe = {}
    probe_run = probe.get("run")
    if probe.get("overall") != "PASS":
        errors.append(f"probe verdict overall={probe.get('overall')!r} fatal={probe.get('fatal')!r}")
    else:
        checks = probe.get("checks") or {}
        for key in FAIL_CLOSED_CHECKS:
            if checks.get(key) is not True:
                errors.append(f"probe check {key} is {checks.get(key)!r}")
        engine = probe.get("engine") or {}
        if engine.get("multi_profile_supported") is not True:
            errors.append("probe multi_profile_supported is not true")
        if engine.get("multi_process_enabled") is not True:
            errors.append("probe multi_process_enabled is not true")
        if engine.get("profile_store_lists_both") is not True:
            errors.append("probe profile_store_lists_both is not true")
        slots = engine.get("slots") or {}
        for label in ("A", "B", "Default"):
            item = slots.get(label)
            if not isinstance(item, dict):
                errors.append(f"probe engine slot {label} missing")
                continue
            if item.get("match") is not True or item.get("read_back") != item.get("expected"):
                errors.append(f"probe slot {label} read-back mismatch: {item!r}")
        server = probe.get("server") or {}
        if server.get("overall") != "PASS":
            errors.append(f"probe app server overall={server.get('overall')!r}")
        if server.get("positive_control") != "PASS":
            errors.append(f"probe positive_control={server.get('positive_control')!r}")
        if server.get("slots_pass") is not True or server.get("probe_errors_empty") is not True:
            errors.append(f"probe server slot/error flags failed: {server!r}")
        probe_run = probe_run or server.get("run")
    if not isinstance(probe_run, str) or not probe_run:
        errors.append("probe run id missing")

    app_starts = find_all(app_lines, "SPIKE4_APP_START")
    app_start = app_starts[-1] if app_starts else None
    if not isinstance(app_start, dict):
        errors.append("missing SPIKE4_APP_START in app-logcat.txt")
        app_start = {}
    app_run = app_start.get("run")
    if not isinstance(app_run, str) or not app_run:
        errors.append("app run id missing")
    app_done_list = find_all(app_lines, "SPIKE4_APP_DONE")
    app_done = app_done_list[-1] if app_done_list else None
    if not isinstance(app_done, dict):
        errors.append("missing SPIKE4_APP_DONE in app-logcat.txt")
        app_done = {}
    elif app_done.get("run") != app_run:
        errors.append(f"app done run mismatch: {app_done.get('run')!r} != {app_run!r}")

    app_errors = find_all(app_lines, "SPIKE4_APP_ERROR")
    errors_by_view: dict[str, list[str]] = {label: [] for label in REJECTED_VIEWS}
    for entry in app_errors:
        view = entry.get("view")
        message = str(entry.get("message", ""))
        if view in errors_by_view:
            errors_by_view[view].append(message)
    for label in REJECTED_VIEWS:
        messages = errors_by_view[label]
        if not messages:
            errors.append(f"app missing rejection error for profile view {label}")
        elif not any("profile" in message.lower() for message in messages):
            errors.append(f"app rejection error for {label} does not mention profile: {messages!r}")

    app_navs = find_all(app_lines, "SPIKE4_APP_NAV")
    for label in REJECTED_VIEWS:
        bad = [entry for entry in app_navs if entry.get("view") == label]
        if bad:
            errors.append(f"rejected profile view {label} navigated: {bad[:2]!r}")
    for label in ("A", "B"):
        seen = [
            entry for entry in app_navs
            if entry.get("view") == label
            and isinstance(entry.get("url"), str)
            and app_run in entry.get("url", "")
            and ("/probe" in entry.get("url", "") or "/set" in entry.get("url", ""))
        ]
        if not seen:
            errors.append(f"valid NSH profile view {label} did not navigate to probe pages")

    server_probe = None
    server_app = None
    if args.server:
        if isinstance(probe_run, str) and probe_run:
            try:
                server_probe = fetch_server(args.server, probe_run)
                (folder / "server-probe.json").write_text(
                    json.dumps(server_probe, indent=2) + "\n", encoding="utf-8"
                )
            except Exception as exc:
                errors.append(f"could not fetch probe server verdict for {probe_run}: {exc}")
        if isinstance(app_run, str) and app_run:
            try:
                server_app = fetch_server(args.server, app_run)
                (folder / "server-app.json").write_text(
                    json.dumps(server_app, indent=2) + "\n", encoding="utf-8"
                )
            except Exception as exc:
                errors.append(f"could not fetch probe server verdict for {app_run}: {exc}")

    if isinstance(server_probe, dict):
        if server_probe.get("overall") != "PASS":
            errors.append(f"server probe overall={server_probe.get('overall')!r} reasons={server_probe.get('reasons')!r}")
        if server_probe.get("positive_control") != "PASS":
            errors.append(f"server probe positive_control={server_probe.get('positive_control')!r}")
        if server_probe.get("reasons"):
            errors.append(f"server probe reasons not empty: {server_probe.get('reasons')!r}")
        slots = server_probe.get("slots") or {}
        for label in ("A", "B", "Default"):
            slot = slots.get(label) or {}
            if slot.get("status") != "PASS":
                errors.append(f"server probe slot {label} status={slot.get('status')!r}")
            if slot.get("probe_error"):
                errors.append(f"server probe slot {label} probe_error={slot.get('probe_error')!r}")
        for check in server_probe.get("checks") or []:
            if check.get("graded") is True and check.get("ok") is not True:
                errors.append(f"server probe failed check {check.get('name')!r}: {check.get('detail')}")
    elif not args.server:
        errors.append("--server not given: server probe verdict not checked")

    if isinstance(server_app, dict):
        if server_app.get("positive_control") != "PASS":
            errors.append(f"server app positive_control={server_app.get('positive_control')!r}")
        slots = server_app.get("slots") or {}
        for label in ("A", "B"):
            slot = slots.get(label) or {}
            if slot.get("status") != "PASS":
                errors.append(f"server app slot {label} status={slot.get('status')!r}")
            if slot.get("probe_error"):
                errors.append(f"server app slot {label} probe_error={slot.get('probe_error')!r}")
        default_slot = slots.get("Default") or {}
        if default_slot.get("probed") is True or default_slot.get("set") is True:
            errors.append("server app Default slot was probed or set; product must never use Default")
        graded = [c for c in (server_app.get("checks") or []) if c.get("graded") is True]
        for check in graded:
            if check.get("slot") in ("A", "B") and check.get("ok") is not True:
                errors.append(f"server app failed check {check.get('name')!r}: {check.get('detail')}")
        retain = [c for c in graded if c.get("name") == "a_retains_after_b_set"]
        if not retain or retain[0].get("ok") is not True:
            errors.append("server app missing or failed a_retains_after_b_set")
    elif not args.server:
        errors.append("--server not given: server app verdict not checked")

    summary = {
        "probe_run": probe_run,
        "app_run": app_run,
        "errors": errors,
    }
    print(json.dumps(summary, indent=2, sort_keys=True))
    ok = not errors
    print("SPIKE4 VERDICTS PASS" if ok else "SPIKE4 VERDICTS FAIL")
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
