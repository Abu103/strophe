#!/usr/bin/env python3
"""Verdict A measurement on Windows: cold start to first shell frame
(process killed each time, median of 20) and idle private bytes 30 s after
start (median of 5), for a Rust twin exe and a TSX twin exe.
"""

from __future__ import annotations

import argparse
import ctypes
import ctypes.wintypes as wt
import json
import os
import pathlib
import statistics
import subprocess
import sys
import tempfile
import time

PROCESS_QUERY_INFORMATION = 0x0400
PROCESS_VM_READ = 0x0010


class PROCESS_MEMORY_COUNTERS_EX(ctypes.Structure):
    _fields_ = [
        ("cb", wt.DWORD),
        ("PageFaultCount", wt.DWORD),
        ("PeakWorkingSetSize", ctypes.c_size_t),
        ("WorkingSetSize", ctypes.c_size_t),
        ("QuotaPeakPagedPoolUsage", ctypes.c_size_t),
        ("QuotaPagedPoolUsage", ctypes.c_size_t),
        ("QuotaPeakNonPagedPoolUsage", ctypes.c_size_t),
        ("QuotaNonPagedPoolUsage", ctypes.c_size_t),
        ("PagefileUsage", ctypes.c_size_t),
        ("PeakPagefileUsage", ctypes.c_size_t),
        ("PrivateUsage", ctypes.c_size_t),
    ]


def private_bytes(pid: int) -> int:
    kernel32 = ctypes.WinDLL("kernel32", use_last_error=True)
    psapi = ctypes.WinDLL("psapi", use_last_error=True)
    kernel32.OpenProcess.restype = wt.HANDLE
    kernel32.OpenProcess.argtypes = [wt.DWORD, wt.BOOL, wt.DWORD]
    handle = kernel32.OpenProcess(PROCESS_QUERY_INFORMATION | PROCESS_VM_READ, False, pid)
    if not handle:
        raise OSError(f"OpenProcess failed: {ctypes.get_last_error()}")
    try:
        counters = PROCESS_MEMORY_COUNTERS_EX()
        counters.cb = ctypes.sizeof(counters)
        psapi.GetProcessMemoryInfo.argtypes = [wt.HANDLE, ctypes.POINTER(PROCESS_MEMORY_COUNTERS_EX), wt.DWORD]
        psapi.GetProcessMemoryInfo.restype = wt.BOOL
        if not psapi.GetProcessMemoryInfo(handle, ctypes.byref(counters), counters.cb):
            raise OSError(f"GetProcessMemoryInfo failed: {ctypes.get_last_error()}")
        return int(counters.PrivateUsage)
    finally:
        kernel32.CloseHandle(handle)


def kill_tree(proc: subprocess.Popen) -> None:
    if proc.poll() is None:
        subprocess.run(
            ["taskkill", "/F", "/T", "/PID", str(proc.pid)],
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
            check=False,
        )
    try:
        proc.wait(timeout=8)
    except Exception:
        try:
            proc.kill()
            proc.wait(timeout=5)
        except Exception:
            pass


def median_stat(values: list[float]) -> dict:
    ordered = sorted(values)
    return {
        "values": [round(v, 2) for v in values],
        "median": round(statistics.median(values), 2),
        "min": round(ordered[0], 2),
        "max": round(ordered[-1], 2),
    }


def measure_exe(exe: pathlib.Path, runs: int, idle_runs: int, idle_seconds: float, ready_dir: pathlib.Path):
    cold: list[float] = []
    for i in range(runs):
        ready = ready_dir / f"{exe.stem}-{i}.ready"
        try:
            ready.unlink()
        except FileNotFoundError:
            pass
        env = os.environ.copy()
        env["RUST_LOG"] = "warn,spike3=info"
        env["SPIKE3_READY_FILE"] = str(ready)
        started = time.perf_counter()
        proc = subprocess.Popen([str(exe)], env=env, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        deadline = started + 25.0
        ready_seen = False
        while time.perf_counter() < deadline:
            if ready.exists() and ready.stat().st_size > 0:
                ready_seen = True
                break
            if proc.poll() is not None:
                break
            time.sleep(0.001)
        elapsed_ms = (time.perf_counter() - started) * 1000.0
        kill_tree(proc)
        if not ready_seen:
            raise RuntimeError(f"{exe.name} did not write ready file on run {i} (exit {proc.returncode})")
        cold.append(elapsed_ms)
        time.sleep(0.25)

    idle: list[float] = []
    for i in range(idle_runs):
        env = os.environ.copy()
        env["RUST_LOG"] = "warn,spike3=info"
        env.pop("SPIKE3_READY_FILE", None)
        proc = subprocess.Popen([str(exe)], env=env, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        try:
            deadline = time.monotonic() + 10.0
            while proc.poll() is None and time.monotonic() < deadline:
                try:
                    private_bytes(proc.pid)
                    break
                except OSError:
                    time.sleep(0.05)
            time.sleep(idle_seconds)
            if proc.poll() is not None:
                raise RuntimeError(f"{exe.name} exited before idle sample {i}: {proc.returncode}")
            idle.append(private_bytes(proc.pid) / 1024.0 / 1024.0)
        finally:
            kill_tree(proc)
        time.sleep(0.5)

    return {
        "cold_start_ms": median_stat(cold),
        "idle_private_mb": median_stat(idle),
    }


def read_twin_log(appdata: str, app_id: str) -> str:
    path = pathlib.Path(appdata) / app_id / "logs" / "app.log"
    if not path.is_file():
        return ""
    return path.read_text(encoding="utf-8", errors="replace")


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--rust-exe", required=True)
    parser.add_argument("--tsx-exe", required=True)
    parser.add_argument("--out", required=True)
    parser.add_argument("--runs", type=int, default=20)
    parser.add_argument("--idle-runs", type=int, default=5)
    parser.add_argument("--idle-seconds", type=float, default=30.0)
    args = parser.parse_args()

    rust_exe = pathlib.Path(args.rust_exe).resolve()
    tsx_exe = pathlib.Path(args.tsx_exe).resolve()
    out = pathlib.Path(args.out)
    if not rust_exe.is_file() or not tsx_exe.is_file():
        print(f"missing twin exe: {rust_exe if not rust_exe.is_file() else tsx_exe}", file=sys.stderr)
        return 1

    with tempfile.TemporaryDirectory(prefix="spike3-ready-") as tmp:
        ready_dir = pathlib.Path(tmp)
        print("measuring Rust twin...", file=sys.stderr, flush=True)
        rust = measure_exe(rust_exe, args.runs, args.idle_runs, args.idle_seconds, ready_dir)
        print("measuring TSX twin...", file=sys.stderr, flush=True)
        tsx = measure_exe(tsx_exe, args.runs, args.idle_runs, args.idle_seconds, ready_dir)

    appdata = os.environ.get("APPDATA", "")
    tsx_log = read_twin_log(appdata, "org.strophe.spike3.tsxtwin")
    rust_log = read_twin_log(appdata, "org.strophe.spike3.rusttwin")
    tsx_called_rust = "tsx_called_rust=true" in tsx_log and "SPIKE3_TWIN_READY" in tsx_log
    rust_ready_logged = "SPIKE3_TWIN_READY" in rust_log

    cold_rust = rust["cold_start_ms"]["median"]
    cold_tsx = tsx["cold_start_ms"]["median"]
    idle_rust = rust["idle_private_mb"]["median"]
    idle_tsx = tsx["idle_private_mb"]["median"]
    cold_delta = cold_tsx - cold_rust
    idle_delta = idle_tsx - idle_rust
    cold_pct = (cold_delta / cold_rust * 100.0) if cold_rust > 0 else 0.0
    idle_pct = (idle_delta / idle_rust * 100.0) if idle_rust > 0 else 0.0
    cold_met = cold_delta <= 0.10 * cold_rust and cold_delta <= 150.0
    idle_met = idle_delta <= 0.10 * idle_rust and idle_delta <= 15.0

    doc = {
        "platform": "windows",
        "method": {
            "cold_cold_start": f"process killed each time; spawn to first animation-frame ready file; median of {args.runs}",
            "idle": f"private bytes {args.idle_seconds:.0f} s after start; median of {args.idle_runs}",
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
            "rust_twin_ready_logged": bool(rust_ready_logged),
            "tsx_log_tail": tsx_log.splitlines()[-5:],
            "rust_log_tail": rust_log.splitlines()[-5:],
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
        print("FAIL: TSX twin log did not record the TSX call into the Rust MD3 core", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
