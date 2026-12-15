#!/usr/bin/env python3
"""Run the Part 5 release-gate demo against the configured HTTPS control plane."""

import datetime
import http.server
import json
import os
from pathlib import Path
import ssl
import subprocess
import sys
import tempfile
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid


class GateError(Exception):
    pass


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args):
        return None


def mask(value):
    if os.environ.get("GITHUB_ACTIONS") == "true":
        print("::add-mask::" + value, flush=True)


def environment(name):
    value = os.environ.get(name)
    if not value:
        raise GateError(f"Set {name} before starting the gate.")
    return value


class ControlPlane:
    def __init__(self):
        origin = urllib.parse.urlsplit(environment("INVARIANT_BACKEND_URL"))
        if (origin.scheme != "https" or not origin.hostname or origin.username or origin.password
                or origin.path not in ("", "/") or origin.query or origin.fragment):
            raise GateError("Use an HTTPS control-plane origin without a path.")
        self.url = origin.geturl().rstrip("/")
        self.token = environment("INVARIANT_CI_TOKEN")
        self.client = urllib.request.build_opener(
            NoRedirect(), urllib.request.HTTPSHandler(
                context=ssl.create_default_context(cafile=os.environ.get("INVARIANT_TEST_CA"))))

    def call(self, path, expected, *, body=None, key=None, binary=False, method=None):
        headers = {"Authorization": "Bearer " + self.token}
        if body is not None:
            headers["Content-Type"] = "application/json"
        if key:
            headers["Idempotency-Key"] = key
        request = urllib.request.Request(self.url + "/api/v1" + path,
                                         data=None if body is None else json.dumps(body).encode(),
                                         headers=headers, method=method)
        try:
            with self.client.open(request, timeout=8) as response:
                if response.status != expected:
                    raise GateError(f"{path} returned unexpected HTTP {response.status}.")
                if expected == 204:
                    return None
                data = response.read(64 * 1024 * 1024 + 1)
                if len(data) > 64 * 1024 * 1024:
                    raise GateError("Control-plane response exceeded the download limit.")
                return data if binary else json.loads(data)
        except urllib.error.HTTPError as error:
            error.close()
            if error.code in (429, 502, 503, 504):
                raise ConnectionError(f"Temporary HTTP {error.code}") from error
            raise GateError(f"{path} returned HTTP {error.code}.") from error


class Candidate(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        if self.path != "/health":
            self.send_error(404)
            return
        if self.headers.get("Authorization") != "Bearer " + self.server.canary:
            self.send_error(401)
            return
        content = json.dumps(self.server.seed).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        # The report should never contain this secret even though the target echoes it in a protected header.
        self.send_header("Set-Cookie", "demo=" + self.server.canary)
        self.end_headers()
        self.wfile.write(content)

    def log_message(self, *_):
        pass


def stop(process):
    if process is not None and process.poll() is None:
        process.terminate()
        try:
            process.wait(timeout=5)
        except subprocess.TimeoutExpired:
            process.kill()
            process.wait()


def run(api, server, temporary, reports):
    baseline = str(uuid.UUID(environment("INVARIANT_BASELINE_ID")))
    candidate = str(uuid.UUID(environment("INVARIANT_CANDIDATE_ID")))
    revision = subprocess.check_output(["git", "rev-parse", "HEAD"], text=True).strip()
    invoker = os.environ.get("GITHUB_RUN_ID", uuid.uuid4().hex)
    key = "release-" + invoker + "-" + os.environ.get("GITHUB_RUN_ATTEMPT", "1")
    conditions = {"seedVersion": "gate-1", "dependencyVersion": "demo-1", "settingsVersion": "demo-1",
                  "concurrency": 1}
    local_url = f"http://127.0.0.1:{server.server_port}"
    request = urllib.request.Request(local_url + "/health",
                                     headers={"Authorization": "Bearer " + server.canary})
    with urllib.request.urlopen(request, timeout=5) as response:
        if json.load(response) != server.seed:
            raise GateError("Candidate readiness did not return its seed.")
    process = None
    agent_id = None
    run_id = None
    payload = {"baselineRevisionId": baseline, "candidateEnvironmentId": candidate,
               "commitSha": revision, "testbed": conditions}
    java = ["java", "-jar", os.environ.get("INVARIANT_AGENT_JAR", "agent/target/invariant-agent-0.1.0-SNAPSHOT.jar")]
    # Give child processes only the credentials they need. The candidate lives in this process.
    agent_env = os.environ.copy()
    agent_env.pop("INVARIANT_CI_TOKEN", None)
    try:
        for attempt in range(3):
            try:
                result = api.call("/runs", 202, body=payload, key=key)
                run_id = str(uuid.UUID(result["runId"]))
                break
            except (urllib.error.URLError, OSError):
                if attempt == 2:
                    raise GateError("Could not obtain the run ID after safe submission retries.") from None
                time.sleep(2)
        print(f"Invariant run {run_id}", flush=True)
        if os.environ.get("INVARIANT_DEMO_AGENT", "start") == "start":
            enrollment = api.call(f"/runs/{run_id}/agent-enrollments", 201, body={"name": "GitHub release gate"})
            enrollment_secret = enrollment["enrollmentCredential"]
            mask(enrollment_secret)
            issued = subprocess.run(java + ["enroll", api.url], check=True, text=True, stdout=subprocess.PIPE,
                                    timeout=15, env=agent_env | {"INVARIANT_ENROLLMENT_CREDENTIAL": enrollment_secret})
            identity = json.loads(issued.stdout)
            agent_id = str(uuid.UUID(identity["agentId"]))
            credential = identity["agentCredential"]
            mask(credential)
            mapping = temporary / "targets.json"
            mapping.write_text(json.dumps({"targets": {candidate: {"baseUrl": local_url, "allowPrivate": True,
                                                                   "testbed": conditions}}}))
            process = subprocess.Popen(java + ["work", api.url, candidate, str(mapping),
                                                str(temporary / "result.json"), run_id],
                                       env=agent_env | {"INVARIANT_AGENT_CREDENTIAL": credential,
                                                        "INVARIANT_DEMO_AUTH": "Bearer " + server.canary})
        # Cap the local loop even if the API cannot supply its deadline.
        end = time.monotonic() + 16 * 60
        while time.monotonic() < end:
            try:
                state = api.call(f"/runs/{run_id}", 200)
                if state["status"] in ("COMPLETED", "ERROR"):
                    for fmt, suffix in (("json", "json"), ("junit", "xml")):
                        report = api.call(f"/runs/{run_id}/report?format={fmt}", 200, binary=True)
                        if any(secret.encode() in report for secret in (api.token, server.canary)):
                            raise GateError("Credential canary detected in a report.")
                        (reports / f"report.{suffix}").write_bytes(report)
                    print(f"Invariant verdict {state['verdict']}", flush=True)
                    return 0 if state["status"] == "COMPLETED" and state["verdict"] == "PASS" else 1
                boundary = datetime.datetime.fromisoformat(state["deadlineAt"]).timestamp() + 20
                end = min(end, time.monotonic() + max(0, boundary - time.time()))
            except (urllib.error.URLError, OSError):
                pass
            time.sleep(2)
        raise GateError(f"Run {run_id} did not settle before the gate deadline.")
    finally:
        stop(process)
        if agent_id:
            try:
                api.call(f"/agents/{agent_id}/revoke", 204, method="POST")
            except (GateError, OSError):
                print("Agent revocation failed. Its run-scoped credential will expire.", flush=True)


def serve_reference():
    credential = environment("INVARIANT_DEMO_AUTH")
    if not credential.startswith("Bearer ") or not credential[7:].isalnum():
        raise GateError("Reference header must be Bearer followed by an alphanumeric canary.")
    with http.server.ThreadingHTTPServer(("127.0.0.1", 8089), Candidate) as server:
        server.canary = credential[7:]
        server.seed = {"active": True}
        print("Known-good reference listening on http://127.0.0.1:8089/health", flush=True)
        try:
            server.serve_forever()
        except KeyboardInterrupt:
            return 0


def main():
    if sys.argv[1:] == ["--serve-reference"]:
        return serve_reference()
    if len(sys.argv) != 1:
        raise GateError("Run without arguments for CI, or use --serve-reference for capture.")
    api = ControlPlane()
    reports = Path(environment("INVARIANT_REPORT_DIR"))
    reports.mkdir(parents=True, exist_ok=True)
    variant = os.environ.get("INVARIANT_DEMO_VARIANT", "clean")
    if variant not in {"clean", "breaking"}:
        raise GateError("Set INVARIANT_DEMO_VARIANT to clean or breaking.")
    with tempfile.TemporaryDirectory(prefix="invariant-gate-") as folder, \
            http.server.ThreadingHTTPServer(("127.0.0.1", 0), Candidate) as candidate:
        candidate.canary = uuid.uuid4().hex
        mask(candidate.canary)
        seed = {"active": True} if variant == "clean" else {}
        # A fresh seed is loaded before the listener services its first request.
        file = Path(folder) / "seed.json"
        file.write_text(json.dumps(seed))
        candidate.seed = json.loads(file.read_text())
        thread = threading.Thread(target=candidate.serve_forever, daemon=True)
        thread.start()
        try:
            return run(api, candidate, Path(folder), reports)
        finally:
            candidate.shutdown()
            thread.join(timeout=5)


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except (GateError, OSError, ValueError, KeyError, subprocess.SubprocessError) as error:
        # Decode and subprocess exceptions can include confidential transport data.
        print(str(error) if isinstance(error, GateError) else "Gate failed before a usable verdict.", flush=True)
        raise SystemExit(1) from None
