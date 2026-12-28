#!/usr/bin/env python3
"""Fail unless every Spike 2 Android harness verdict is PASS.

Reads fail-closed.json, phase1.json and restore.json from the given folder
(default results/spike2) and prints a short JSON summary. Any missing file,
invalid JSON, FAIL verdict, read-back mismatch, failed check or probe error
fails the run closed.
"""

from __future__ import annotations

import json
import pathlib
import sys


def load(folder: pathlib.Path, name: str):
    path = folder / name
    if not path.is_file():
        print("%s: missing" % name)
        return None
    try:
        return json.loads(path.read_text(encoding="utf-8-sig"))
    except Exception as exc:
        print("%s: invalid JSON: %s" % (name, exc))
        return None


def check_true(obj, keys, errors, prefix=""):
    if not isinstance(obj, dict):
        errors.append("%s is not an object" % (prefix or "checks"))
        return
    for key in keys:
        if obj.get(key) is not True:
            errors.append("%s%s is not true (%r)" % (prefix, key, obj.get(key)))


def engine_ok(engine, errors, prefix):
    if not isinstance(engine, dict):
        errors.append("%s engine missing" % prefix)
        return
    if engine.get("multi_profile_supported") is not True:
        errors.append("%s multi_profile_supported is not true" % prefix)
    if engine.get("multi_process_enabled") is not True:
        errors.append("%s multi_process_enabled is not true" % prefix)
    if engine.get("profile_store_lists_both") is not True:
        errors.append("%s profile_store_lists_both is not true" % prefix)
    slots = engine.get("slots")
    if not isinstance(slots, dict):
        errors.append("%s engine slots missing" % prefix)
        return
    for label in ("A", "B", "Default"):
        item = slots.get(label)
        if not isinstance(item, dict):
            errors.append("%s engine slot %s missing" % (prefix, label))
            continue
        if item.get("match") is not True or item.get("read_back") != item.get("expected"):
            errors.append("%s engine slot %s read-back mismatch: %r" % (prefix, label, item))


def probe_errors_empty(item, errors, prefix):
    errors_list = item.get("probe_errors")
    if isinstance(errors_list, list) and errors_list:
        errors.append("%s probe_errors is not empty: %s" % (prefix, errors_list))
    elif errors_list is not None and not isinstance(errors_list, list):
        errors.append("%s probe_errors is not a list" % prefix)


def main() -> int:
    folder = pathlib.Path(sys.argv[1] if len(sys.argv) > 1 else "results/spike2")
    names = ("fail-closed.json", "phase1.json", "restore.json")
    data = {name: load(folder, name) for name in names}
    errors = []
    summary = {}
    for name in names:
        item = data[name]
        if not isinstance(item, dict):
            errors.append("%s missing or invalid" % name)
            summary[name] = None
            continue
        overall = item.get("overall")
        summary[name] = overall
        if overall != "PASS":
            errors.append("%s overall=%r fatal=%r" % (name, overall, item.get("fatal")))
        probe_errors_empty(item, errors, name)

    fail_closed = data["fail-closed.json"] or {}
    phase1 = data["phase1.json"] or {}
    restore = data["restore.json"] or {}

    check_true(
        fail_closed.get("checks") or {},
        [
            "default_name_rejected",
            "default_name_has_no_view",
            "empty_name_rejected",
            "null_name_rejected",
            "forced_readback_mismatch_rejected",
            "forced_readback_mismatch_has_no_view",
            "valid_binding_readback_ok",
            "profile_store_lists_valid",
        ],
        errors,
        "fail-closed.checks.",
    )
    fc_engine = fail_closed.get("engine") or {}
    if fc_engine.get("multi_profile_supported") is not True:
        errors.append("fail-closed engine multi_profile_supported is not true")

    if phase1.get("phase1_complete") is not True:
        errors.append("phase1_complete is not true")
    check_true(
        phase1.get("checks") or {},
        [
            "engine_readback_ok",
            "probe_server_ok",
            "positive_control_ok",
            "cookie_names_ok",
            "bridge_ok",
            "permission_prompt_ok",
            "popup_sharing_store_ok",
            "download_auth_ok",
            "isolation_ok",
        ],
        errors,
        "phase1.checks.",
    )
    engine_ok(phase1.get("engine"), errors, "phase1")
    if phase1.get("probe_server_overall") != "PASS":
        errors.append("phase1 probe_server_overall is not PASS")
    if phase1.get("positive_control") != "PASS":
        errors.append("phase1 positive_control is not PASS")

    check_true(
        restore.get("checks") or {},
        [
            "engine_readback_ok",
            "restart_same_profiles",
            "probe_server_ok",
            "positive_control_ok",
            "bridge_ok",
            "permission_prompt_ok",
            "popup_sharing_store_ok",
            "download_auth_ok",
            "isolation_ok",
        ],
        errors,
        "restore.checks.",
    )
    engine_ok(restore.get("engine"), errors, "restore")
    if restore.get("restart_same_profiles") is not True:
        errors.append("restore restart_same_profiles is not true")
    if restore.get("probe_server_overall") != "PASS":
        errors.append("restore probe_server_overall is not PASS")
    if restore.get("positive_control") != "PASS":
        errors.append("restore positive_control is not PASS")

    for label, item in (("phase1", phase1), ("restore", restore)):
        isolation = item.get("isolation") or {}
        for store in (
            "script_cookie",
            "http_only_cookie",
            "local_storage",
            "session_storage",
            "indexed_db",
            "cache_storage",
            "service_worker",
            "http_cache",
        ):
            if isolation.get(store) != "PASS":
                errors.append("%s isolation %s is %r" % (label, store, isolation.get(store)))
        for name in ("download_auth", "permission_prompt", "popup_sharing_store"):
            status = (item.get(name) or {}).get("status")
            if status != "PASS":
                errors.append("%s %s status is %r" % (label, name, status))
        bridge = item.get("bridge") or {}
        if bridge.get("ok") is not True:
            errors.append("%s bridge is not PASS" % label)

    checks = {
        "verdicts": summary,
        "fail_closed": fail_closed.get("checks") or {},
        "phase1_checks": phase1.get("checks") or {},
        "restore_checks": restore.get("checks") or {},
        "phase1_engine": phase1.get("engine") or {},
        "restore_engine": restore.get("engine") or {},
        "errors": errors,
    }
    print(json.dumps(checks, indent=2, sort_keys=True))
    ok = not errors
    print("SPIKE2 VERDICTS PASS" if ok else "SPIKE2 VERDICTS FAIL")
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
