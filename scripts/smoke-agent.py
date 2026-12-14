#!/usr/bin/env python3
"""Run one-shot agent claims against a temporary loopback HTTP target."""

import copy
import datetime
import gzip
import json
import os
from pathlib import Path
import subprocess
import tempfile
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

ROOT = Path(__file__).resolve().parents[1]
JAR = ROOT / "agent/target/invariant-agent-0.1.0-SNAPSHOT.jar"
TOKEN = "invariant-controlled-credential-canary"
TESTBED = {"seedVersion": "seed-1", "dependencyVersion": "mock-1", "settingsVersion": "dev-1", "concurrency": 1}


class Target(BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def do_GET(self):
        self.server.seen.append((self.path, self.headers.get("Authorization")))
        route = self.path.split("?")[0]
        body = {
            "active": True, "secret": TOKEN, "items": [{"id": "a", "price": 10}, {"id": "b", "price": 4}],
            "tags": ["sale", "sale", "new"], "a/b": {"~internal": "hidden"}
        }
        status, content_type = 200, "Application/JSON; charset=utf-8"
        if route == "/test/candidate":
            body.update(items=[{"id": "b", "price": 4}, {"id": "a", "price": 10.1}], tags=["new", "sale", "sale"])
        elif route == "/test/regression":
            del body["active"]
            body["items"] = [{"id": "b", "price": 4}, {"id": "a", "price": 10.2}]
            body["tags"] = ["sale", "new"]
        elif route == "/test/inferred":
            body["active"] = "yes"
            body["optional"] = 1
            body["tags"].append("ignored")
        elif route == "/test/duplicate-key":
            body["items"][1]["id"] = "a"
        elif route == "/test/echo":
            body[TOKEN] = "unsafe dynamic key"
        elif route == "/test/redirect":
            status = 302
        elif route == "/test/unsupported":
            content_type = "text/plain"
        elif route == "/test/timeout":
            time.sleep(3)
        elif route == "/test/gzip":
            body = {"padding": "x" * 4000}

        payload = json.dumps(body).encode()
        if route == "/test/invalid":
            payload = b'{"duplicate":1,"duplicate":2}'
        elif route == "/test/null":
            payload = b"null"
        elif route == "/test/gzip":
            payload = gzip.compress(payload)

        try:
            self.send_response(status)
            self.send_header("Content-Type", content_type)
            self.send_header("Set-Cookie", TOKEN)
            if route == "/test/redirect":
                self.send_header("Location", "/test/should-never-run")
            if route == "/test/gzip":
                self.send_header("Content-Encoding", "gzip")
            self.send_header("Content-Length", str(len(payload)))
            self.end_headers()
            if self.command != "HEAD":
                self.wfile.write(payload)
        except (BrokenPipeError, ConnectionResetError):
            pass

    do_HEAD = do_GET
    do_POST = do_GET


def run(server, directory):
    config = {"targets": {"controlled": {
        "baseUrl": f"http://127.0.0.1:{server.server_port}/test", "allowPrivate": True, "testbed": TESTBED,
    }}}
    claim = {
        "taskId": "local-task", "runId": "local-run", "mode": "CAPTURE",
        "attemptNumber": 1, "leaseVersion": 1, "sampleIndex": 0, "samplePhase": "FUNCTIONAL",
        "fixtureFormatVersion": 1, "comparisonEngineVersion": "1",
        "fixtureRevision": {
            "id": "fixture-revision", "testCaseId": "fixture", "version": 1,
            "createdAt": "2026-01-01T00:00:00Z", "name": "Controlled fixture",
            "comparisonPolicyRevisionId": "comparison-v1", "mandatory": True,
            "request": {
                "method": "GET", "path": "/baseline",
                "query": [{"name": "tag", "value": "a b"}, {"name": "tag", "value": "x&y"}],
                "headers": {"authorization": {"secretRef": "INVARIANT_SMOKE_TARGET_AUTH"}},
            },
            "policy": {
                "ignoredPaths": ["/secret", "/a~1b/~0internal"], "numericTolerance": 0.1,
                "arrayPolicies": [
                    {"pointer": "/items", "order": "KEYED", "keyPointer": "/id"},
                    {"pointer": "/tags", "order": "UNORDERED"},
                ],
            },
            "schema": {"type": "object", "required": ["active"], "properties": {"active": {"type": "boolean"}}},
        },
        "environment": {
            "id": "controlled", "projectId": "local-project", "version": 1, "createdAt": "2026-01-01T00:00:00Z",
            "retiredAt": None, "alias": "Local controlled", "role": "KNOWN_GOOD", "baseUrl": None,
            "allowedHosts": ["127.0.0.1"], "secretRefs": ["INVARIANT_SMOKE_TARGET_AUTH"],
            "timeoutMs": None, "concurrency": None,
        },
        "testbed": TESTBED,
        "redactionPolicyRevisionId": "redaction-v1", "redactionPolicyFormatVersion": 1,
        "redactionPolicy": {"removeBodyPaths": ["/a~1b/~0internal", "/secret"]},
        "timeoutMs": 2000, "responseCapBytes": 4096, "concurrency": 5, "mutationAllowed": False,
    }
    claim_file, config_file = directory / "claim.json", directory / "config.json"
    env = dict(os.environ, INVARIANT_SMOKE_TARGET_AUTH=f"Bearer {TOKEN}")

    def execute(task, local=config, *, expired=False, credential=True):
        task = copy.deepcopy(task)
        now = datetime.datetime.now(datetime.timezone.utc)
        task.update(leaseExpiresAt=(now + datetime.timedelta(seconds=-1 if expired else 30)).isoformat(),
                    deadlineAt=(now + datetime.timedelta(minutes=1)).isoformat())
        claim_file.write_text(json.dumps(task))
        config_file.write_text(json.dumps(local))
        process = subprocess.run(
            ["java", "-jar", str(JAR), "execute", str(claim_file), str(config_file)],
            env=env if credential else {key: value for key, value in env.items() if key != "INVARIANT_SMOKE_TARGET_AUTH"},
            capture_output=True, text=True, check=True, timeout=10,
        )
        assert not process.stderr and TOKEN not in process.stdout, "Unsafe agent output or diagnostics"
        result = json.loads(process.stdout)
        assert result["attemptNumber"] == 1 and result["leaseVersion"] == 1
        return result

    def at(path, source=claim):
        updated = copy.deepcopy(source)
        updated["fixtureRevision"]["request"]["path"] = path
        return updated

    def error(result, reason, certainty):
        assert (result["outcome"], result["reasonCode"], result["requestState"]) == (
            "EXECUTION_ERROR", reason, certainty
        ), result
        assert "observation" not in result

    def codes(result):
        return [(item["ruleId"], item["pointer"]) for item in result["findings"]]

    capture = execute(claim)
    assert capture["evidenceComplete"] and capture["findings"] == [], capture
    observed = capture["observation"]
    assert observed["headers"] == {"content-type": ["application/json"]}
    assert observed["redactedHeaders"] == ["set-cookie"]
    assert observed["redactedPaths"] == ["/a~1b/~0internal", "/secret"]
    assert observed["body"]["a/b"] == {} and "secret" not in observed["body"]
    assert server.seen == [("/test/baseline?tag=a%20b&tag=x%26y", f"Bearer {TOKEN}")]

    replay = at("/candidate")
    replay.update(mode="REPLAY", approvedReference={
        "baselineRevisionId": "approved-1", "observations": [observed],
        "schemaSource": "EXPLICIT", "schema": claim["fixtureRevision"]["schema"], "testbed": TESTBED,
    })
    matched = execute(replay)
    assert matched["evidenceComplete"] and matched["findings"] == [], matched
    regression = at("/regression", replay)
    result = execute(regression)
    assert result["evidenceComplete"], result
    assert codes(result) == [
        ("ARRAY_MEMBERSHIP_CHANGED", "/tags"), ("SCHEMA_VIOLATION", "/active"), ("VALUE_CHANGED", "/items/1/price"),
    ], result
    assert execute(regression)["findings"] == result["findings"]

    mismatch = copy.deepcopy(regression)
    mismatch["approvedReference"].pop("testbed")
    result = execute(mismatch)
    assert not result["evidenceComplete"] and ("TESTBED_NOT_COMPARABLE", "") in codes(result)
    assert ("SCHEMA_VIOLATION", "/active") in codes(result)
    result = execute(at("/duplicate-key", replay))
    assert not result["evidenceComplete"] and ("ARRAY_KEY_INVALID", "/items") in codes(result)

    no_schema = copy.deepcopy(claim)
    del no_schema["fixtureRevision"]["schema"]
    no_schema["fixtureRevision"]["policy"] = {"ignoredPaths": ["/secret", "/a~1b/~0internal", "/tags/3"]}
    inferred_replay = at("/inferred", no_schema)
    inferred_replay.update(mode="REPLAY", approvedReference={
        "baselineRevisionId": "inferred-1", "observations": [observed],
        "schemaSource": "INFERRED", "testbed": TESTBED,
    })
    result = execute(inferred_replay)
    assert result["evidenceComplete"] and codes(result) == [
        ("OBSERVED_TYPE_CHANGED", "/active"), ("OPTIONAL_FIELD_ADDED", "/optional"),
    ], result
    no_schema["fixtureRevision"]["policy"] = {}
    for route, state in [("/invalid", "INVALID_JSON"), ("/unsupported", "UNSUPPORTED_CONTENT_TYPE"), ("/null", "JSON")]:
        result = execute(at(route, no_schema))
        assert result["observation"]["bodyState"] == state, result
        assert ("body" in result["observation"]) == (state == "JSON"), result
    head = at("/baseline", no_schema)
    head["fixtureRevision"]["request"]["method"] = "HEAD"
    result = execute(head)
    assert result["evidenceComplete"] and result["observation"]["bodyState"] == "EMPTY"

    capped = at("/gzip", no_schema)
    capped["responseCapBytes"] = 128
    result = execute(capped)
    assert result["observation"]["bodyState"] == "TRUNCATED" and "body" not in result["observation"], result

    error(execute(at("/echo")), "REDACTION_FAILED", "MAY_HAVE_REACHED_TARGET")
    direct_array = copy.deepcopy(claim)
    direct_array["redactionPolicy"]["removeBodyPaths"] = ["/items/0"]
    error(execute(direct_array), "REDACTION_FAILED", "MAY_HAVE_REACHED_TARGET")

    count = len(server.seen)
    result = execute(at("/redirect"))
    assert result["observation"]["status"] == 302 and len(server.seen) == count + 1, result
    assert all("should-never-run" not in path for path, _ in server.seen)

    no_private = copy.deepcopy(config)
    no_private["targets"]["controlled"]["allowPrivate"] = False
    count = len(server.seen)
    error(execute(claim, no_private), "TARGET_POLICY_DENIED", "NOT_SENT")
    error(execute(at("/%2e%2e/private")), "TARGET_POLICY_DENIED", "NOT_SENT")
    error(execute(claim, expired=True), "TARGET_TIMEOUT", "NOT_SENT")
    error(execute(claim, credential=False), "SECRET_REFERENCE_MISSING", "NOT_SENT")
    misplaced = copy.deepcopy(claim)
    misplaced["fixtureRevision"]["request"]["query"][0]["value"] = TOKEN
    error(execute(misplaced), "TARGET_POLICY_DENIED", "NOT_SENT")
    denied_host = copy.deepcopy(claim)
    denied_host["environment"]["allowedHosts"] = ["localhost"]
    error(execute(denied_host), "TARGET_POLICY_DENIED", "NOT_SENT")
    mutation = copy.deepcopy(claim)
    mutation["fixtureRevision"]["request"]["method"] = "POST"
    error(execute(mutation), "MUTATION_ISOLATION_MISSING", "NOT_SENT")
    assert len(server.seen) == count
    isolated = dict(TESTBED, isolationConfirmed=True, resetConfirmed=True)
    mutation.update(testbed=isolated, mutationAllowed=True)
    isolated_config = copy.deepcopy(config)
    isolated_config["targets"]["controlled"].update(testbed=isolated, allowMutations=True)
    assert execute(mutation, isolated_config)["evidenceComplete"], "Isolated mutation failed"

    timeout = at("/timeout")
    timeout["timeoutMs"] = 1200
    count = len(server.seen)
    error(execute(timeout), "TARGET_TIMEOUT", "MAY_HAVE_REACHED_TARGET")
    assert len(server.seen) == count + 1


if __name__ == "__main__":
    if not JAR.is_file():
        raise SystemExit("Build the agent with ./mvnw -pl agent -am verify first.")
    with ThreadingHTTPServer(("127.0.0.1", 0), Target) as server, tempfile.TemporaryDirectory() as directory:
        server.seen = []
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        try:
            run(server, Path(directory))
        finally:
            server.shutdown()
    print("Agent smoke passed. Verified capture, replay, redaction, bounded HTTP and mutation policy.")
