#!/usr/bin/env python3
"""Fail unless every Spike 1 Windows harness verdict is PASS.

Reads fail-closed.json, phase1.json and restore.json from the given folder
(default results/spike1) and prints a short JSON summary of the checks.
"""

from __future__ import annotations

import json
import pathlib
import sys


def load(folder: pathlib.Path, name: str):
    path = folder / name
    if not path.exists():
        print("%s: missing" % name)
        return None
    try:
        return json.loads(path.read_text(encoding="utf-8-sig"))
    except Exception as exc:  # invalid JSON is a fail, not a crash
        print("%s: invalid JSON: %s" % (name, exc))
        return None


def main() -> int:
    folder = pathlib.Path(sys.argv[1] if len(sys.argv) > 1 else "results/spike1")
    names = ("fail-closed.json", "phase1.json", "restore.json")
    data = {name: load(folder, name) for name in names}
    ok = True
    summary = {}
    for name in names:
        item = data[name] or {}
        overall = item.get("overall")
        summary[name] = overall
        if overall != "PASS":
            ok = False
            reason = item.get("fatal") or item.get("probe_errors") or ""
            print("%s: overall=%s %s" % (name, overall, json.dumps(reason)))
    phase1 = data["phase1.json"] or {}
    restore = data["restore.json"] or {}
    fail_closed = data["fail-closed.json"] or {}
    if phase1.get("phase1_complete") is not True:
        summary["phase1_complete"] = phase1.get("phase1_complete")
        ok = False
    checks = {
        "verdicts": summary,
        "fail_closed": fail_closed.get("checks") or {},
        "phase1_checks": phase1.get("checks") or {},
        "cookie_names": phase1.get("cookie_names") or {},
        "permission_prompt_restore": restore.get("permission_prompt") or {},
        "popup_restore": restore.get("popup_sharing_store") or {},
        "isolation": restore.get("isolation") or {},
        "download_auth": restore.get("download_auth") or {},
        "bridge": restore.get("bridge") or {},
        "engine_restart_same_paths": restore.get("restart_same_paths"),
    }
    print(json.dumps(checks, indent=2, sort_keys=True))
    print("SPIKE1 VERDICTS PASS" if ok else "SPIKE1 VERDICTS FAIL")
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
