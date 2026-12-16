#!/usr/bin/env python3
"""Exercise the actual demo fixtures and Java workers against an HTTPS workspace."""

import http.cookiejar
import json
import os
from pathlib import Path
import signal
import ssl
import subprocess
import sys
import time
from urllib import request
from uuid import uuid4

ROOT = Path(__file__).resolve().parent
TESTBED = {"seedVersion": "shop-1", "dependencyVersion": "stdlib-1", "settingsVersion": "demo-1", "concurrency": 1}


def main():
    origin = os.environ.get("INVARIANT_BACKEND_URL", "https://localhost:8443")
    ssl_context = ssl.create_default_context(cafile=os.environ.get("INVARIANT_TEST_CA"))
    client = request.build_opener(request.HTTPSHandler(context=ssl_context),
                                  request.HTTPCookieProcessor(http.cookiejar.CookieJar()))
    headers = {}

    def call(path, body=None, *, post=False, etag=None):
        write = post or body is not None
        sent = dict(headers)
        if write:
            sent.update({"Content-Type": "application/json", "Idempotency-Key": uuid4().hex})
        if etag:
            sent["If-Match"] = etag
        data = json.dumps(body).encode() if body is not None else None
        req = request.Request(origin + "/api/v1" + path, data, sent, method="POST" if write else "GET")
        with client.open(req, timeout=10) as response:
            payload = response.read()
            return json.loads(payload) if payload else None, response.headers

    def stop(process):
        if process.poll() is None:
            os.killpg(process.pid, signal.SIGTERM)
        process.wait(timeout=10)

    def target(scenario, port):
        return subprocess.Popen([sys.executable, str(ROOT / "shop.py"), scenario, "--port", str(port)],
                                stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, start_new_session=True)

    def settle(run_id):
        deadline = time.monotonic() + 90
        while time.monotonic() < deadline:
            run, _ = call("/runs/" + run_id)
            if run["completedAt"]:
                assert run["progress"]["cases"]["successful"] == 3, run
                return run
            time.sleep(0.5)
        raise TimeoutError(f"Run {run_id} did not settle")

    if state_file := os.environ.get("INVARIANT_SMOKE_SESSION_FILE"):
        # Hosted verification uses an existing, disposable browser session for this origin.
        state = json.loads(Path(state_file).read_text())
        if state["origin"] != origin:
            raise ValueError("The browser session belongs to a different origin")
        headers["Cookie"] = state["cookie"]
        session, _ = call("/session")
        if not session["activeWorkspace"]:
            raise ValueError("Select the disposable workspace in the hosted browser session")
    else:
        session, _ = call("/local-session", {"key": os.environ["INVARIANT_LOCAL_WORKSPACE_KEY"]})
    headers["X-CSRF-Token"] = session["csrfToken"]
    project, _ = call("/projects", {"name": f"Lamp Shop smoke {uuid4().hex[:8]}"})
    prefix = "/projects/" + project["id"]
    fixtures = prefix + "/test-cases"
    preview, _ = call(fixtures + "/imports/preview", json.loads((ROOT / "fixtures.json").read_text()))
    assert (preview["ready"], preview["invalid"], preview["duplicate"]) == (3, 0, 0)
    assert call(fixtures)[0]["items"] == []
    call(fixtures + "/imports/" + preview["previewId"] + "/commit", post=True)
    assert len(call(fixtures)[0]["items"]) == 3
    processes = []
    environments = {}
    try:
        for alias, role, port in [("reference", "KNOWN_GOOD", 8090), ("candidate", "CANDIDATE", 8091)]:
            processes.append(target("clean", port))
            environment, _ = call(prefix + "/environments", {"alias": alias, "role": role, "allowedHosts": ["127.0.0.1"]})
            environments[alias] = environment["id"]
            enrollment, _ = call(prefix + "/agent-enrollments", {"name": alias, "environmentIds": [environment["id"]]})
            worker = subprocess.Popen([sys.executable, str(ROOT / "worker.py"), alias, "--origin", origin,
                                       "--jar", str(ROOT.parent / "agent/target/invariant-agent-0.1.0-SNAPSHOT.jar")],
                                      stdin=subprocess.PIPE, text=True, start_new_session=True)
            processes.append(worker)
            worker.stdin.write(enrollment["enrollmentCredential"] + "\n")
            worker.stdin.close()
        capture, _ = call(prefix + "/baselines", {"environmentId": environments["reference"], "testbed": TESTBED,
                                                  "commitSha": "a" * 40})
        settle(capture["runId"])
        baseline = "/baselines/" + capture["baselineId"]
        _, tag = call(baseline)
        call(baseline + "/approve", {"name": "Lamp Shop approved", "confirmed": True, "rationale": "Demo capture"},
             etag=tag["ETag"])
        for scenario, expected in [("clean", "PASS"), ("warning", "PASS"), ("breaking", "FAIL")]:
            # The candidate agent keeps its enrollment as the target switches versions.
            if scenario != "clean":
                stop(processes[2])
                processes[2] = target(scenario, 8091)
                time.sleep(0.3)
            replay, _ = call("/runs", {"baselineRevisionId": capture["baselineId"],
                                       "candidateEnvironmentId": environments["candidate"], "testbed": TESTBED,
                                       "commitSha": uuid4().hex + "01234567"})
            assert settle(replay["runId"])["verdict"] == expected, scenario
            report, _ = call("/runs/" + replay["runId"] + "/report?format=json")
            if scenario != "clean":
                pointer = "/priceCents" if scenario == "warning" else "/active"
                assert pointer in json.dumps(report), pointer
            print(f"{scenario}: {expected}", flush=True)
    finally:
        for process in reversed(processes):
            stop(process)
        agents, _ = call(prefix + "/agents")
        for agent in agents["items"]:
            call("/agents/" + agent["id"] + "/revoke", post=True)


if __name__ == "__main__":
    main()
