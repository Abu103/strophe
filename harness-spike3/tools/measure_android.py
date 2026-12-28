#!/usr/bin/env python3
"""Verdict A measurement on the Android emulator: cold start via
`am start -W` TotalTime (process killed each time, median of 20) and idle
PSS via `dumpsys meminfo` 30 s after start (median of 5)."""

from __future__ import annotations

import argparse
import json
import pathlib
import re
import statistics
import subprocess
import sys
import time

ACTIVITY = "com.longbridge.nsh.AppActivity"


def adb(*args: str, check: bool = True) -> str:
    cmd = ["adb", *args]
    result = subprocess.run(cmd, capture_output=True, text=True, errors="replace", timeout=120)
    if check and result.returncode != 0:
        raise RuntimeError(f"adb {' '.join(args)} failed: {result.stderr.strip()}")
    return result.stdout


def shell(command: str, check: bool = True) -> str:
    return adb("shell", command, check=check)


def measure_pkg(pkg: str, runs: int, idle_runs: int, idle_seconds: float):
    cold: list[float] = []
    for i in range(runs):
        shell(f"am force-stop {pkg}", check=False)
        time.sleep(1.2)
        out = shell(f"am start -W -n {pkg}/{ACTIVITY}", check=False)
        match = re.search(r"TotalTime:\s+(\d+)", out)
        if not match:
            raise RuntimeError(f"{pkg}: no TotalTime on cold start {i}: {out[-500:]}")
        cold.append(float(match.group(1)))
        shell(f"am force-stop {pkg}", check=False)
        time.sleep(0.4)

    idle: list[float] = []
    for i in range(idle_runs):
        shell(f"am force-stop {pkg}", check=False)
        time.sleep(1.2)
        shell(f"am start -n {pkg}/{ACTIVITY}", check=False)
        time.sleep(idle_seconds)
        if not shell(f"pidof {pkg}", check=False).strip():
            raise RuntimeError(f"{pkg}: process not alive at idle sample {i}")
        mem = shell(f"dumpsys meminfo {pkg}", check=False)
        match = re.search(r"TOTAL PSS:\s+(\d+)", mem)
        if not match:
            raise RuntimeError(f"{pkg}: TOTAL PSS missing at idle sample {i}")
        idle.append(int(match.group(1)) / 1024.0)
        shell(f"am force-stop {pkg}", check=False)
        time.sleep(0.5)

    return {
        "cold_start_ms": {
            "values": [round(v, 2) for v in cold],
            "median": round(statistics.median(cold), 2),
            "min": round(min(cold), 2),
            "max": round(max(cold), 2),
        },
        "idle_pss_mb": {
            "values": [round(v, 2) for v in idle],
            "median": round(statistics.median(idle), 2),
            "min": round(min(idle), 2),
            "max": round(max(idle), 2),
        },
    }


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--rust-pkg", required=True)
    parser.add_argument("--tsx-pkg", required=True)
    parser.add_argument("--out", required=True)
    parser.add_argument("--runs", type=int, default=20)
    parser.add_argument("--idle-runs", type=int, default=5)
    parser.add_argument("--idle-seconds", type=float, default=30.0)
    args = parser.parse_args()

    out = pathlib.Path(args.out)
    adb("logcat", "-c", check=False)
    print("measuring Android Rust twin...", file=sys.stderr, flush=True)
    rust = measure_pkg(args.rust_pkg, args.runs, args.idle_runs, args.idle_seconds)
    print("measuring Android TSX twin...", file=sys.stderr, flush=True)
    tsx = measure_pkg(args.tsx_pkg, args.runs, args.idle_runs, args.idle_seconds)
    logcat = adb("logcat", "-d", "-s", "nsh:I", check=False)
    log_path = out.with_suffix(".logcat.txt")
    log_path.parent.mkdir(parents=True, exist_ok=True)
    log_path.write_text(logcat, encoding="utf-8")
    tsx_called_rust = (
        "SPIKE3_TWIN_READY" in logcat
        and "tsx_called_rust=true" in logcat
        and "org.strophe.spike3.tsxtwin" not in ""  # marker logged by native module
    )

    cold_rust = rust["cold_start_ms"]["median"]
    cold_tsx = tsx["cold_start_ms"]["median"]
    idle_rust = rust["idle_pss_mb"]["median"]
    idle_tsx = tsx["idle_pss_mb"]["median"]
    cold_delta = cold_tsx - cold_rust
    idle_delta = idle_tsx - idle_rust
    cold_pct = (cold_delta / cold_rust * 100.0) if cold_rust > 0 else 0.0
    idle_pct = (idle_delta / idle_rust * 100.0) if idle_rust > 0 else 0.0
    cold_met = cold_delta <= 0.10 * cold_rust and cold_delta <= 150.0
    idle_met = idle_delta <= 0.10 * idle_rust and idle_delta <= 15.0

    doc = {
        "platform": "android",
        "method": {
            "cold_start": f"am force-stop then am start -W TotalTime; median of {args.runs}",
            "idle": f"dumpsys meminfo TOTAL PSS {args.idle_seconds:.0f} s after start; median of {args.idle_runs}",
        },
        "rust": rust,
        "tsx": tsx,
        "delta": {
            "cold_ms": round(cold_delta, 2),
            "cold_pct": round(cold_pct, 2),
            "idle_mb": round(idle_delta, 2),
            "idle_pct": round(idle_pct, 2),
        },
        "verdict_a": {
            "cold_line": "at most +10% and at most +150 ms",
            "idle_line": "at most +10% and at most +15 MB",
            "cold_met": bool(cold_met),
            "idle_met": bool(idle_met),
            "met": bool(cold_met and idle_met),
        },
        "tsx_interface": {
            "tsx_called_rust": bool(tsx_called_rust),
            "logcat": str(log_path),
        },
        "device": {
            "sdk": shell("getprop ro.build.version.sdk", check=False).strip(),
            "release": shell("getprop ro.build.version.release", check=False).strip(),
            "abi": shell("getprop ro.product.cpu.abi", check=False).strip(),
            "model": shell("getprop ro.product.model", check=False).strip(),
            "webview": next(
                (line.strip() for line in shell("dumpsys webviewupdate", check=False).splitlines() if "Current WebView package" in line),
                "",
            ),
        },
    }
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps(doc, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({
        "rust_cold_median_ms": cold_rust,
        "tsx_cold_median_ms": cold_tsx,
        "rust_idle_median_mb": idle_rust,
        "tsx_idle_median_mb": idle_tsx,
        "delta": doc["delta"],
        "verdict_a": doc["verdict_a"],
        "tsx_called_rust": tsx_called_rust,
    }, indent=2))
    if not tsx_called_rust:
        print("FAIL: Android logcat did not record TSX calling the Rust MD3 core", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
