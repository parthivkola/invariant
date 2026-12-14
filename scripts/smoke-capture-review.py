#!/usr/bin/env python3
"""Exercise database-backed review using the packaged agent and a temporary HTTP target."""

import concurrent.futures
import http.cookiejar
import json
import os
from pathlib import Path
import subprocess
import tempfile
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib import error, request
import uuid

ROOT = Path(__file__).resolve().parents[1]
AGENT = ROOT / "agent/target/invariant-agent-0.1.0-SNAPSHOT.jar"
TESTBED = {"seedVersion": "seed-1", "dependencyVersion": "mock-1", "settingsVersion": "dev-1", "concurrency": 1}


class Target(BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def do_GET(self):
        body = b'{"active":true}'
        if self.path.startswith("/changed/"):
            body = b"{}"
        elif self.path.startswith("/drift/"):
            body = b'{"active":false}'
        self.send_response(200 if self.path.endswith("/health") else 404)
        self.send_header("content-type", "application/json")
        self.send_header("content-length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)


def run(server, tmp):
    key = os.environ.get("INVARIANT_LOCAL_WORKSPACE_KEY")
    if not key:
        raise SystemExit("Export the same INVARIANT_LOCAL_WORKSPACE_KEY used to start the backend.")
    base = os.environ.get("INVARIANT_BACKEND_URL", "http://127.0.0.1:8080") + "/api/v1"
    cookie = http.cookiejar.CookieJar()
    client = request.build_opener(request.HTTPCookieProcessor(cookie))
    csrf = {}

    def call(method, path, status, body=None, *, headers=None):
        sent = csrf | (headers or {})
        data = None
        if body is not None:
            sent["Content-Type"] = "application/json"
            data = json.dumps(body).encode()
        try:
            response = client.open(request.Request(base + path, data, sent, method=method), timeout=10)
        except error.HTTPError as exc:
            response = exc
        with response:
            raw = response.read()
            result = json.loads(raw) if raw else None
            expected = status if isinstance(status, tuple) else (status,)
            assert response.status in expected, (method, path, status, response.status, result)
            return result, response.headers

    def once():
        return {"Idempotency-Key": uuid.uuid4().hex}

    login, _ = call("POST", "/local-session", 200, {"key": key})
    csrf["X-CSRF-Token"] = login["csrfToken"]
    project, _ = call("POST", "/projects", 201, {"name": "Capture review smoke"})
    project_path = f"/projects/{project['id']}"

    def environment(alias, role):
        return call("POST", project_path + "/environments", 201, {
            "alias": alias, "role": role, "allowedHosts": ["127.0.0.1"]
        })

    known, known_headers = environment("known", "KNOWN_GOOD")
    candidate, _ = environment("candidate", "CANDIDATE")
    fixture_write = {"name": "Health", "request": {"path": "/health"},
                     "schema": {"type": "object", "required": ["active"]}}
    fixture, _ = call("POST", project_path + "/test-cases", 201, fixture_write, headers=once())
    first = fixture["currentRevision"]
    fixture_path = f"/test-cases/{fixture['id']}"

    request_body = {"environmentId": known["id"], "commitSha": "a" * 40, "testbed": TESTBED}
    capture_key = once()
    capture, response = call("POST", project_path + "/baselines", 202, request_body, headers=capture_key)
    assert response["Location"].endswith("/runs/" + capture["runId"])
    assert call("POST", project_path + "/baselines", 202, request_body, headers=capture_key)[0] == capture
    assert call("POST", project_path + "/baselines", 409,
                request_body | {"commitSha": "b" * 40}, headers=capture_key)[0]["code"] == "IDEMPOTENCY_CONFLICT"
    baseline_path = f"/baselines/{capture['baselineId']}"
    draft, draft_headers = call("GET", baseline_path, 200)
    assert not draft["mandatoryEvidenceComplete"] and draft["approvalStatus"] == "DRAFT"
    approval = {"name": "Known response", "rationale": "Verified the expected health shape", "confirmed": True}
    assert call("POST", baseline_path + "/approve", 409, approval,
                headers=once() | {"If-Match": draft_headers["ETag"]})[0]["code"] == "BASELINE_NOT_APPROVABLE"
    call("POST", baseline_path + "/approve", 422, approval | {"confirmed": False},
         headers=once() | {"If-Match": draft_headers["ETag"]})

    call("PATCH", f"/environments/{known['id']}", 200, {"alias": "known-new"},
         headers={"If-Match": known_headers["ETag"]})

    def execute(run_id, *, prefix="", conditions=TESTBED, check_pin=True, missing_mapping=False):
        local = f"/local-execution/runs/{run_id}"
        claim, _ = call("POST", local + "/claim", 200)
        call("POST", local + "/claim", 204)
        if check_pin:
            pinned = claim["fixtureRevision"]
            assert pinned["id"] == first["id"] and pinned["request"]["path"] == "/health"
            assert pinned["comparisonPolicyRevisionId"] == first["comparisonPolicyRevisionId"]
            assert pinned["policy"] == first["policy"]
        claim_file, mapping_file = tmp / "claim.json", tmp / "mapping.json"
        claim_file.write_text(json.dumps(claim))
        mapping = {} if missing_mapping else {claim["environment"]["id"]: {
            "baseUrl": f"http://127.0.0.1:{server.server_port}{prefix}", "allowPrivate": True, "testbed": conditions
        }}
        mapping_file.write_text(json.dumps({"targets": mapping}))
        completed = subprocess.run(["java", "-jar", str(AGENT), "execute", str(claim_file), str(mapping_file)],
                                   check=True, capture_output=True, text=True, timeout=10)
        payload = json.loads(completed.stdout)
        endpoint = local + f"/tasks/{claim['taskId']}/result"
        result_key = once()
        if missing_mapping:
            assert payload["outcome"] == "EXECUTION_ERROR" and payload["reasonCode"] == "LOCAL_MAPPING_MISSING"
        else:
            # A structurally unsafe observation must leave the original lease available.
            forged = payload | {"observation": payload["observation"] | {"headers": {"authorization": ["canary"]}}}
            call("POST", endpoint, 422, forged, headers=result_key)
        receipt, _ = call("POST", endpoint, 200, payload, headers=result_key)
        assert call("POST", endpoint, 200, payload, headers=result_key)[0] == receipt
        assert call("POST", endpoint, 409, payload, headers=once())[0]["code"] == "RESULT_CONFLICT"
        run_view, _ = call("GET", f"/runs/{run_id}", 200)
        cases, _ = call("GET", f"/runs/{run_id}/results", 200)
        return claim, run_view, cases["items"][0]

    claim, captured, case = execute(capture["runId"])
    assert claim["environment"]["alias"] == "known" and claim["environment"]["version"] == 1
    assert captured["status"] == "COMPLETED" and captured["verdict"] is None
    assert case["evidenceComplete"] and case["observedTestbed"] == TESTBED
    assert case["fixtureRevisionId"] == first["id"] and case["runObservation"]["body"] == {"active": True}
    assert call("POST", baseline_path + "/approve", 412, approval,
                headers=once() | {"If-Match": draft_headers["ETag"]})[0]["code"] == "STALE_RESOURCE"

    for disposition in ("REJECT_UNINTENDED_REGRESSION", "ACCEPT_INTENTIONAL_CHANGE",
                        "IGNORE_DOCUMENTED_DIFFERENCE", "INVESTIGATE"):
        event = {"disposition": disposition, "rationale": "Checked the captured evidence"}
        event_key = once()
        decision, _ = call("POST", baseline_path + "/reviews", 201, event, headers=event_key)
        assert decision["disposition"] == disposition and decision["reviewerId"] and decision["createdAt"]
        assert decision["baselineId"] == capture["baselineId"]
        assert call("POST", baseline_path + "/reviews", 201, event, headers=event_key)[0] == decision
    page, _ = call("GET", baseline_path + "/reviews?limit=2", 200)
    assert len(page["items"]) == 2 and page["nextCursor"]
    older, _ = call("GET", baseline_path + "/reviews?limit=2&cursor=" + page["nextCursor"], 200)
    assert len(older["items"]) == 2 and older["nextCursor"] is None

    draft, latest = call("GET", baseline_path, 200)
    assert draft["approvalStatus"] == "DRAFT" and draft["mandatoryEvidenceComplete"]
    approval_headers = once() | {"If-Match": latest["ETag"]}
    # A second reviewer with the same precondition can never approve twice.
    rival_headers = once() | {"If-Match": latest["ETag"]}
    with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
        approvals = list(pool.map(lambda headers: call(
            "POST", baseline_path + "/approve", (200, 412), approval, headers=headers
        ), (approval_headers, rival_headers)))
    winner = next(i for i, (body, _) in enumerate(approvals) if body.get("approvalStatus") == "APPROVED")
    approved, approved_headers = approvals[winner]
    assert approvals[1 - winner][0]["code"] == "STALE_RESOURCE"
    approval_headers = (approval_headers, rival_headers)[winner]
    assert approved["approvalStatus"] == "APPROVED" and approved["approvedBy"] and approved["approvedAt"]
    assert call("POST", baseline_path + "/approve", 200, approval, headers=approval_headers)[0] == approved
    listed, _ = call("GET", project_path + "/baselines", 200)
    assert listed["items"][0] == approved

    def schedule():
        return call("POST", "/runs", 202, {
            "baselineRevisionId": capture["baselineId"], "candidateEnvironmentId": candidate["id"],
            "commitSha": "b" * 40, "testbed": TESTBED
        }, headers=once())[0]["runId"]

    # Approval changes fixture coverage and its ETag, so read the current representation before editing.
    _, fixture_headers = call("GET", fixture_path, 200)
    edits, edited_headers = call("POST", fixture_path + "/revisions", 201,
                                fixture_write | {"request": {"path": "/ready"},
                                                 "policy": {"valueSeverity": "BREAKING"}},
                                headers=once() | {"If-Match": fixture_headers["ETag"]})
    assert edits["currentRevision"]["id"] != first["id"]
    assert edits["currentRevision"]["policy"]["valueSeverity"] == "BREAKING"

    pinned, passed, case = execute(schedule())
    assert passed["verdict"] == "PASS" and case["baselineObservation"]["body"] == {"active": True}
    assert case["runObservation"]["body"] == case["baselineObservation"]["body"]
    assert pinned["approvedReference"]["testbed"] == TESTBED
    assert pinned["redactionPolicyRevisionId"] == claim["redactionPolicyRevisionId"]

    call("POST", fixture_path + "/retire", 204, headers={"If-Match": edited_headers["ETag"]})
    _, advisory, case = execute(schedule(), prefix="/drift")
    assert advisory["verdict"] == "PASS"
    assert any(item["finding"]["ruleId"] == "VALUE_CHANGED" and item["finding"]["severity"] == "WARNING"
               and item["finding"]["pointer"] == "/active" for item in case["findings"])
    print("PASS: Replays after fixture edit and retirement use the original request and comparison policy.")

    breaking, incomplete, missing = schedule(), schedule(), schedule()
    call("POST", baseline_path + "/retire", 204, headers={"If-Match": approved_headers["ETag"]})
    assert call("POST", "/runs", 409, {
        "baselineRevisionId": capture["baselineId"], "candidateEnvironmentId": candidate["id"],
        "commitSha": "b" * 40, "testbed": TESTBED
    }, headers=once())[0]["code"] == "BASELINE_UNAVAILABLE"

    _, failed, case = execute(breaking, prefix="/changed")
    assert failed["verdict"] == "FAIL"
    finding = next(item for item in case["findings"] if item["finding"]["ruleId"] == "SCHEMA_VIOLATION")
    assert finding["finding"]["pointer"] == "/active"
    assert finding in call("GET", f"/results/{case['id']}", 200)[0]["findings"]
    review_url = f"/results/{case['id']}/reviews"
    event = {"disposition": "ACCEPT_INTENTIONAL_CHANGE", "rationale": "Reviewed only", "findingId": finding["id"]}
    result_review, _ = call("POST", review_url, 201, event, headers=once())
    assert result_review["fixtureRevisionId"] == first["id"]
    assert result_review["comparisonPolicyRevisionId"] == first["comparisonPolicyRevisionId"]
    assert call("GET", review_url, 200)[0]["items"] == [result_review]
    assert call("GET", f"/runs/{breaking}", 200)[0]["verdict"] == "FAIL"
    call("POST", review_url, 404, event | {"findingId": str(uuid.uuid4())}, headers=once())
    _, inconclusive, case = execute(incomplete, conditions=TESTBED | {"seedVersion": "different"})
    assert inconclusive["verdict"] == "INCONCLUSIVE" and not case["evidenceComplete"]
    _, errored, case = execute(missing, missing_mapping=True)
    assert errored["verdict"] == "ERROR" and case["mandatory"] and case["evidenceState"] == "MISSING"
    assert "runObservation" not in case
    print("PASS: Unchanged response passes, required-field removal fails at /active, and missing evidence cannot pass.")

    # A completed capture with mismatched observed conditions must remain unapprovable.
    call("POST", project_path + "/test-cases", 201, fixture_write | {"name": "Health second"}, headers=once())
    second, _ = call("POST", project_path + "/baselines", 202, request_body, headers=once())
    _, unreviewable, _ = execute(second["runId"], conditions={}, check_pin=False)
    assert unreviewable["status"] == "COMPLETED"
    detail = f"/baselines/{second['baselineId']}"
    draft, latest = call("GET", detail, 200)
    assert not draft["mandatoryEvidenceComplete"]
    assert call("POST", detail + "/approve", 409, approval | {"name": "Second"},
                headers=once() | {"If-Match": latest["ETag"]})[0]["code"] == "BASELINE_NOT_APPROVABLE"
    assert call("GET", detail, 200)[0]["approvalStatus"] == "DRAFT"
    print("PASS: A completed capture with incomplete mandatory evidence remains a draft after approval returns 409.")


if __name__ == "__main__":
    if not AGENT.is_file():
        raise SystemExit("Build the agent with ./mvnw verify first.")
    with ThreadingHTTPServer(("127.0.0.1", 0), Target) as server, tempfile.TemporaryDirectory() as tmp:
        threading.Thread(target=server.serve_forever, daemon=True).start()
        try:
            run(server, Path(tmp))
        finally:
            server.shutdown()
    print("Capture review smoke passed, including frozen replay, all dispositions and incomplete-evidence rejection.")
