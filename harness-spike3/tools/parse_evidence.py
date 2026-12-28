#!/usr/bin/env python3
"""Parse Spike 3 functional harness logs into evidence JSON and fail closed.

Accepts a Windows app.log or an Android logcat dump. It extracts the
SPIKE3_* evidence lines and nsh::fps lines, groups the fps lines by the
rail/sheet/palette phase markers, computes p50/p95/max and the share of
frames over one refresh interval, and returns 0 only when every pass line
has evidence.
"""

from __future__ import annotations

import json
import pathlib
import re
import statistics
import sys

FPS = re.compile(
    r"fps\s+(?P<fps>\d+)/(?P<hz>\d+)\s+frame\s+(?P<frame>[\d.]+/[\d.]+/[\d.]+/[\d.]+)\s+"
    r"gap\s+(?P<gap>[\d.]+/[\d.]+/[\d.]+/[\d.]+)\s+over\s+(?P<over>\d+)%"
)


def stat(text: str) -> list[float]:
    return [float(v) for v in text.split("/")]


def trailing_json(line: str, tag: str):
    idx = line.find(tag)
    if idx < 0:
        return None
    rest = line[idx + len(tag):].strip()
    if not rest.startswith("{"):
        return None
    try:
        return json.loads(rest[rest.find("{"):])
    except Exception:
        # Some logcat prefixes append junk after the JSON; try raw decode.
        try:
            obj, _ = json.JSONDecoder().raw_decode(rest[rest.find("{"):])
            return obj
        except Exception:
            return None


def parse_log(path: pathlib.Path):
    text = path.read_text(encoding="utf-8", errors="replace")
    events = {
        "start": None,
        "initial_tokens": None,
        "retheme": None,
        "clue": None,
        "done": None,
        "phases": [],
        "nav": [],
        "errors": [],
    }
    fps_lines = []
    current_phase = "startup"
    phase_lines: dict[str, list[dict]] = {}
    for raw in text.splitlines():
        line = raw.strip()
        if "SPIKE3_START " in line:
            events["start"] = trailing_json(line, "SPIKE3_START")
        elif "SPIKE3_INITIAL_TOKENS " in line:
            events["initial_tokens"] = trailing_json(line, "SPIKE3_INITIAL_TOKENS")
        elif "SPIKE3_RETHEME " in line:
            events["retheme"] = trailing_json(line, "SPIKE3_RETHEME")
        elif "SPIKE3_CLUE " in line:
            events["clue"] = trailing_json(line, "SPIKE3_CLUE")
        elif "SPIKE3_DONE " in line:
            events["done"] = trailing_json(line, "SPIKE3_DONE")
        elif "SPIKE3_NAV " in line:
            value = trailing_json(line, "SPIKE3_NAV")
            if value is not None:
                events["nav"].append(value)
        elif "SPIKE3_PHASE " in line:
            value = trailing_json(line, "SPIKE3_PHASE")
            if value is not None:
                events["phases"].append(value)
                name = value.get("phase")
                if name in ("rail", "sheet", "palette"):
                    current_phase = name
                    phase_lines.setdefault(name, [])
                elif name in ("end", "clue"):
                    current_phase = "after"
        elif any(tag in line for tag in ("SPIKE3_SERVER_ERROR", "SPIKE3_WEBVIEW_ERROR", "SPIKE3_INITIAL_THEME_ERROR", "SPIKE3_CHANGED_THEME_ERROR", "SPIKE3_TICK_PANIC")):
            events["errors"].append(line[-400:])
        elif "nsh::fps:" in line or "nsh::fps " in line:
            m = FPS.search(line)
            if m:
                frame = stat(m.group("frame"))
                gap = stat(m.group("gap"))
                item = {
                    "fps": int(m.group("fps")),
                    "hz": int(m.group("hz")),
                    "frame": frame,
                    "gap": gap,
                    "over": int(m.group("over")),
                    "phase": current_phase,
                }
                fps_lines.append(item)
                if current_phase in ("rail", "sheet", "palette"):
                    phase_lines.setdefault(current_phase, []).append(item)

    def summarize(items: list[dict]):
        if not items:
            return None
        hz = statistics.median(i["hz"] for i in items)
        over_max = max(i["over"] for i in items)
        return {
            "seconds": len(items),
            "hz": hz,
            "refresh_ms": round(1000.0 / hz, 2) if hz else None,
            "frame_p50_ms": round(statistics.median(i["frame"][1] for i in items), 2),
            "frame_p95_ms": round(max(i["frame"][2] for i in items), 2),
            "frame_max_ms": round(max(i["frame"][3] for i in items), 2),
            "frame_mean_ms_max": round(max(i["frame"][0] for i in items), 2),
            "gap_p50_ms": round(statistics.median(i["gap"][1] for i in items), 2),
            "gap_p95_ms": round(max(i["gap"][2] for i in items), 2),
            "gap_max_ms": round(max(i["gap"][3] for i in items), 2),
            "over_pct_last": items[-1]["over"],
            "over_pct_max": over_max,
            "within_one_refresh_pct_min": 100 - over_max,
            "fps_median": statistics.median(i["fps"] for i in items),
        }

    summaries = {name: summarize(phase_lines.get(name, [])) for name in ("rail", "sheet", "palette")}
    return events, summaries, len(fps_lines)


def main() -> int:
    if len(sys.argv) < 3:
        print("usage: parse_evidence.py <log> <out.json>", file=sys.stderr)
        return 2
    log_path = pathlib.Path(sys.argv[1])
    out_path = pathlib.Path(sys.argv[2])
    if not log_path.is_file():
        print(f"missing log: {log_path}", file=sys.stderr)
        return 1
    events, summaries, total_fps = parse_log(log_path)
    failures = []
    start = events.get("start")
    retheme = events.get("retheme")
    clue = events.get("clue")
    if not isinstance(start, dict):
        failures.append("missing SPIKE3_START")
    if not isinstance(retheme, dict):
        failures.append("missing SPIKE3_RETHEME")
    else:
        if retheme.get("changed") is not True:
            failures.append("retheme primary did not change")
        if retheme.get("same_process") is not True or retheme.get("no_restart") is not True:
            failures.append("retheme did not preserve process/restart")
        if retheme.get("md3_and_shadcn_tokens_present") is not True:
            failures.append("MD3/shadcn tokens missing after retheme")
    if not isinstance(clue, dict):
        failures.append("missing SPIKE3_CLUE")
    else:
        if clue.get("updated") is not True or clue.get("beta_title_seen") is not True:
            failures.append("clue card did not update with beta title/url")
    for phase in ("rail", "sheet", "palette"):
        summary = summaries.get(phase)
        if not summary:
            failures.append(f"no nsh::fps lines for phase {phase}")
        elif summary["over_pct_last"] > 5:
            failures.append(
                f"phase {phase}: over {summary['over_pct_last']}% > 5% (fewer than 95% of frames within one refresh)"
            )
    if events.get("errors"):
        failures.append("harness errors: " + "; ".join(events["errors"][:5]))
    doc = {
        "source_log": str(log_path),
        "events": events,
        "frame": summaries,
        "nsh_fps_lines": total_fps,
        "failures": failures,
        "verdict": "PASS" if not failures else "FAIL",
    }
    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_text(json.dumps(doc, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({"verdict": doc["verdict"], "failures": failures, "frame": summaries}, indent=2))
    return 0 if not failures else 1


if __name__ == "__main__":
    sys.exit(main())
