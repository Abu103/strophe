#!/usr/bin/env python3
"""Smoke test for probe_server.py on alternate ports (default 18750/18751).

Starts the real server as a subprocess, drives every endpoint with Python's
standard library, prints the exact observed outputs and stops the server.
Run from this directory:

  python smoke_test.py
  python smoke_test.py --main-port 18750 --second-port 18751
"""

from __future__ import annotations

import argparse
import http.cookiejar
import json
import re
import socket
import subprocess
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path


def make_opener():
    jar = http.cookiejar.CookieJar()
    return urllib.request.build_opener(urllib.request.HTTPCookieProcessor(jar)), jar


def request(opener, method, url, data=None, headers=None):
    body = None
    req_headers = dict(headers or {})
    if data is not None:
        if isinstance(data, (dict, list)):
            body = json.dumps(data).encode("utf-8")
            req_headers.setdefault("Content-Type", "application/json")
        else:
            body = data.encode("utf-8") if isinstance(data, str) else data
    req = urllib.request.Request(url, data=body, headers=req_headers, method=method)
    try:
        resp = opener.open(req, timeout=10)
        raw = resp.read().decode("utf-8", "replace")
        return resp.status, resp.headers, raw
    except urllib.error.HTTPError as exc:
        raw = exc.read().decode("utf-8", "replace")
        return exc.code, exc.headers, raw


def wait_for_port(host, port, timeout=10.0):
    deadline = time.time() + timeout
    last = None
    while time.time() < deadline:
        try:
            with socket.create_connection((host, port), timeout=0.5):
                return
        except OSError as exc:
            last = exc
            time.sleep(0.1)
    raise RuntimeError("server did not listen on %s:%d: %s" % (host, port, last))


def banner(title):
    print("\n" + "=" * 72)
    print(title)
    print("=" * 72)


def main(argv=None):
    parser = argparse.ArgumentParser(description="Smoke test the One Ring probe server")
    parser.add_argument("--main-port", type=int, default=18750)
    parser.add_argument("--second-port", type=int, default=18751)
    parser.add_argument("--run", default="smoke1")
    args = parser.parse_args(argv)

    host = "127.0.0.1"
    main_base = "http://%s:%d" % (host, args.main_port)
    second_base = "http://%s:%d" % (host, args.second_port)
    run = args.run
    script = Path(__file__).with_name("probe_server.py")
    server = subprocess.Popen(
        [sys.executable, str(script), "--host", host,
         "--main-port", str(args.main_port), "--second-port", str(args.second_port)],
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        text=True,
    )
    failures = []
    try:
        wait_for_port(host, args.main_port)
        wait_for_port(host, args.second_port)

        opener_a, jar_a = make_opener()
        opener_b, jar_b = make_opener()
        opener_c, jar_c = make_opener()

        banner("0. Index and second origin")
        status, headers, body = request(opener_a, "GET", main_base + "/")
        print("GET %s/ -> HTTP %d, %d bytes" % (main_base, status, len(body)))
        status2, headers2, body2 = request(opener_a, "GET", second_base + "/")
        print("GET %s/ -> HTTP %d, %d bytes" % (second_base, status2, len(body2)))
        print("second origin User-Agent/Server headers: Server=%r" % headers2.get("Server"))

        banner("1. GET /set?run=%s&slot=A" % run)
        status, headers, body = request(opener_a, "GET", main_base + "/set?run=%s&slot=A" % run)
        set_cookies = headers.get_all("Set-Cookie") or []
        print("HTTP %d" % status)
        for cookie in set_cookies:
            print("Set-Cookie: %s" % cookie)
        match = re.search(r'const PROBE_VALUE = "([0-9a-f]+)";', body)
        if not match:
            failures.append("/set page did not expose PROBE_VALUE")
            raise RuntimeError("no PROBE_VALUE in /set page")
        value_a = match.group(1)
        print("PROBE_VALUE from /set page: %s" % value_a)
        print("jar A cookie names after /set: %s" % sorted(c.name for c in jar_a))
        if not any("HttpOnly" in c for c in set_cookies):
            failures.append("/set did not mark cookies HttpOnly")
        if not any(c.name == "probe_http_" + run for c in jar_a):
            failures.append("/set did not set probe_http cookie")

        banner("2. GET /probe pages and GET /cache headers and counter")
        status, headers, body = request(opener_a, "GET", main_base + "/probe?run=%s&slot=A" % run)
        print("GET /probe?run=%s&slot=A -> HTTP %d, contains probe status: %s"
              % (run, status, 'id="probe-status"' in body))
        if status != 200 or 'id="probe-status"' not in body:
            failures.append("/probe page missing status element")

        status, headers, body = request(opener_a, "GET", main_base + "/cache/%s" % run,
                                        headers={"X-Probe-Slot": "A"})
        print("GET /cache/%s (slot A) -> HTTP %d" % (run, status))
        print("Cache-Control: %s" % headers.get("Cache-Control"))
        print("X-Probe-Hit: %s" % headers.get("X-Probe-Hit"))
        print("body: %r" % body.strip())
        if headers.get("Cache-Control") != "public, max-age=3600":
            failures.append("/cache Cache-Control mismatch: %r" % headers.get("Cache-Control"))
        if headers.get("X-Probe-Hit") != "1":
            failures.append("/cache first hit header mismatch: %r" % headers.get("X-Probe-Hit"))

        status, headers, body = request(opener_b, "GET", main_base + "/cache/%s" % run,
                                        headers={"X-Probe-Slot": "B"})
        print("GET /cache/%s (slot B) -> HTTP %d, X-Probe-Hit: %s, body: %r"
              % (run, status, headers.get("X-Probe-Hit"), body.strip()))
        status, headers, body = request(opener_c, "GET", main_base + "/cache/%s" % run,
                                        headers={"X-Probe-Slot": "Default"})
        print("GET /cache/%s (slot Default) -> HTTP %d, X-Probe-Hit: %s, body: %r"
              % (run, status, headers.get("X-Probe-Hit"), body.strip()))
        status, headers, body = request(opener_a, "GET", main_base + "/stats?run=%s" % run)
        stats = json.loads(body)
        print("GET /stats?run=%s -> HTTP %d, %s"
              % (run, status, json.dumps(stats["cache_hits"], sort_keys=True)))
        if stats["cache_hits"]["total"] != 3:
            failures.append("/cache counter did not reach 3: %r" % stats["cache_hits"])

        banner("3. POST /probe results for slots A, B and Default")
        present = {
            "scriptCookie": {"state": "present", "value": value_a},
            "httpOnly": {"state": "present", "value": value_a},
            "localStorage": {"state": "present", "value": value_a},
            "sessionStorage": {"state": "present", "value": value_a},
            "indexedDB": {"state": "present", "value": value_a},
            "cacheStorage": {"state": "present", "value": value_a},
            "serviceWorker": {"state": "present", "value": value_a, "controlled": True},
        }
        absent = {k: {"state": "absent"} for k in present}

        status, headers, body = request(opener_a, "POST", main_base + "/probe?run=%s&slot=A" % run,
                                        data={"stores": present, "simulated": True})
        response = json.loads(body)
        print("POST /probe slot=A -> HTTP %d, ok=%s, slot A verdict: %s"
              % (status, response.get("ok"), response["verdict"]["slots"]["A"]["status"]))

        status, headers, body = request(opener_b, "POST", main_base + "/probe?run=%s&slot=B" % run,
                                        data={"stores": absent, "simulated": True})
        response = json.loads(body)
        print("POST /probe slot=B (absent) -> HTTP %d, ok=%s, slot B verdict: %s"
              % (status, response.get("ok"), response["verdict"]["slots"]["B"]["status"]))
        status, headers, body = request(opener_c, "POST", main_base + "/probe?run=%s&slot=Default" % run,
                                        data={"stores": absent, "simulated": True})
        response = json.loads(body)
        print("POST /probe slot=Default (absent) -> HTTP %d, ok=%s, slot Default verdict: %s"
              % (status, response.get("ok"), response["verdict"]["slots"]["Default"]["status"]))

        banner("4. Cookie round trip: /cookie/set, /cookie/echo, /download")
        status, headers, body = request(opener_a, "GET",
                                        main_base + "/cookie/set?run=%s&slot=A" % run)
        print("GET /cookie/set (jar A) -> HTTP %d" % status)
        for cookie in headers.get_all("Set-Cookie") or []:
            print("Set-Cookie: %s" % cookie)
        status, headers, body = request(opener_a, "GET",
                                        main_base + "/cookie/echo?run=%s&slot=A" % run)
        echo_a = json.loads(body)
        print("GET /cookie/echo (jar A) -> HTTP %d, received: %s"
              % (status, json.dumps(echo_a["received"], sort_keys=True)))
        if "probe_http_" + run not in echo_a["received"]:
            failures.append("/cookie/echo did not receive probe_http cookie in jar A")
        status, headers, body = request(opener_b, "GET",
                                        main_base + "/cookie/echo?run=%s&slot=B" % run)
        echo_b = json.loads(body)
        print("GET /cookie/echo (jar B) -> HTTP %d, received: %s"
              % (status, json.dumps(echo_b["received"], sort_keys=True)))
        if echo_b["received"]:
            failures.append("/cookie/echo jar B should be empty: %r" % echo_b["received"])

        status, headers, body = request(opener_a, "GET",
                                        main_base + "/download?run=%s&slot=A" % run)
        print("GET /download (jar A with login) -> HTTP %d" % status)
        print("Content-Disposition: %s" % headers.get("Content-Disposition"))
        for cookie in headers.get_all("Set-Cookie") or []:
            print("Set-Cookie: %s" % cookie)
        print("body: %r" % body.strip())
        if status != 200 or not headers.get("Content-Disposition", "").startswith("attachment"):
            failures.append("/download with login cookie did not return attachment")
        status, headers, body = request(opener_b, "GET",
                                        main_base + "/download?run=%s&slot=B" % run)
        print("GET /download (jar B without login) -> HTTP %d, body: %r" % (status, body.strip()))
        if status != 401:
            failures.append("/download without login cookie should be 401, got %d" % status)

        banner("5. Page endpoints: /popup, /popup/child, /perm, /bridge")
        for path in ("/popup?run=%s&slot=A" % run, "/popup/child?run=%s&slot=A&via=smoke" % run,
                     "/perm?run=%s&slot=A" % run, "/bridge?run=%s&slot=A" % run):
            status, headers, body = request(opener_a, "GET", main_base + path)
            print("GET %s -> HTTP %d, %d bytes" % (path, status, len(body)))
            if status != 200:
                failures.append("page %s returned %d" % (path, status))

        banner("6. POST /report and GET /report")
        status, headers, body = request(opener_a, "POST", main_base + "/report",
                                        data={"type": "note", "run": run, "slot": "A",
                                              "payload": {"message": "smoke report"}})
        report_response = json.loads(body)
        print("POST /report -> HTTP %d, %s" % (status, json.dumps(report_response, sort_keys=True)))
        if not report_response.get("ok"):
            failures.append("/report POST failed")
        status, headers, body = request(opener_a, "GET", main_base + "/report?run=%s" % run)
        reports = json.loads(body)
        print("GET /report?run=%s -> HTTP %d, report types: %s, count: %d"
              % (run, status, [r["type"] for r in reports["reports"]], len(reports["reports"])))
        if not any(r["type"] == "note" for r in reports["reports"]):
            failures.append("/report did not retain the note report")

        banner("7. GET /results?run=%s (JSON verdicts)" % run)
        status, headers, body = request(opener_a, "GET", main_base + "/results?run=%s" % run)
        verdict = json.loads(body)
        print("HTTP %d" % status)
        print("overall: %s" % verdict["overall"])
        print("positive_control: %s" % verdict["positive_control"])
        print("slots: %s" % json.dumps(
            {s: {"set": v["set"], "probed": v["probed"], "status": v["status"]}
             for s, v in verdict["slots"].items()}, sort_keys=True))
        print("reasons: %s" % json.dumps(verdict["reasons"]))
        print("checks ok: %d/%d graded true, %d failed" % (
            sum(1 for c in verdict["checks"] if c["graded"] and c["ok"] is True),
            sum(1 for c in verdict["checks"] if c["graded"]),
            sum(1 for c in verdict["checks"] if c["graded"] and c["ok"] is False)))
        if verdict["overall"] != "PASS":
            failures.append("smoke verdict expected PASS, got %s: %s"
                            % (verdict["overall"], verdict["reasons"]))
        status, headers, body = request(opener_a, "GET",
                                        main_base + "/results?run=%s&format=html" % run)
        print("GET /results?run=%s&format=html -> HTTP %d, contains overall: %s"
              % (run, status, "overall" in body))
        if status != 200 or "<table>" not in body:
            failures.append("/results HTML page missing table")

        banner("8. Negative verdict: error probe is a fail, not absent")
        run_err = run + "-err"
        request(opener_a, "GET", main_base + "/set?run=%s&slot=A" % run_err)
        status, headers, body = request(opener_a, "POST",
                                        main_base + "/probe?run=%s&slot=A" % run_err,
                                        data={"error": "simulated probe failure", "stores": {}})
        err_verdict = json.loads(body)["verdict"]
        print("POST /probe with error -> overall: %s, slot A status: %s"
              % (err_verdict["overall"], err_verdict["slots"]["A"]["status"]))
        print("first reason: %s" % (err_verdict["reasons"][0] if err_verdict["reasons"] else "-"))
        if err_verdict["overall"] != "FAIL" or err_verdict["slots"]["A"]["status"] != "FAIL":
            failures.append("errored probe was not graded FAIL")

    finally:
        server.terminate()
        try:
            out, err = server.communicate(timeout=5)
        except subprocess.TimeoutExpired:
            server.kill()
            out, err = server.communicate(timeout=5)
        banner("9. Server stopped")
        print("process return code: %s" % server.returncode)
        print("server stderr (startup and request log):")
        print(err.strip())

    if failures:
        banner("SMOKE TEST FAILED")
        for failure in failures:
            print("FAIL: " + failure)
        return 1
    banner("SMOKE TEST PASSED")
    print("All endpoints responded as expected; probe server stopped.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
