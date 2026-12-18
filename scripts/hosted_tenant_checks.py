"""Exercise FR-00 tenant ownership through the real hosted-profile API."""

import datetime
import secrets
import subprocess
import time
from urllib.parse import urlencode
from xml.etree import ElementTree


TESTBED = {"seedVersion": "tenant-seed", "dependencyVersion": "mock-1",
           "settingsVersion": "tenant-1", "concurrency": 1}
AGENT = {"agentVersion": "tenant-smoke-1", "protocolVersion": 1}


def check_tenant_execution(api, db, stateless, alice, bob, bob_ci):
    alice_browser, alice_csrf, alice_project, alice_candidate = alice
    bob_browser, bob_csrf, bob_project = bob
    a = f"/projects/{alice_project}"
    b = f"/projects/{bob_project}"

    def browser(client, token, method, path, expect, data=None, **options):
        return api(client, "/api/v1" + path, expect=expect, method=method, json_data=data, csrf=token, **options)

    def member_a(method, path, expect, data=None, **options):
        return browser(alice_browser, alice_csrf, method, path, expect, data, **options)

    def member_b(method, path, expect, data=None, **options):
        return browser(bob_browser, bob_csrf, method, path, expect, data, **options)

    def machine(credential, method, path, expect, data=None, *, idem=None, **options):
        headers = {"X-Agent-Protocol-Version": "1"}
        if idem is not None:
            headers["Idempotency-Key"] = idem
        return api(stateless, "/api/v1" + path, expect=expect, method=method, json_data=data,
                   bearer=credential, headers=headers, **options)

    def sql(statement, **variables):
        settings = [f"--set={key}={value}" for key, value in variables.items()]
        return subprocess.check_output(
            ["docker", "exec", "-i", db, "psql", "-XqtA", "-v", "ON_ERROR_STOP=1",
             "-U", "invariant", "-d", "invariant", *settings],
            input=statement, text=True,
        ).strip()

    def key():
        return {"Idempotency-Key": secrets.token_hex(16)}

    def env(member, project, role):
        return member("POST", project + "/environments", 201,
                      {"alias": role.lower(), "role": role, "allowedHosts": ["127.0.0.1"]})["id"]

    def preview(member, project, name):
        return member("POST", project + "/test-cases/imports/preview", 200, {"fixtures": [
            {"name": name, "request": {"path": "/health"}, "schema": {"type": "object", "required": ["active"]}}
        ]})["previewId"]

    alice_preview = preview(member_a, a, "Alice health")
    bob_preview = preview(member_b, b, "Bob health")
    import_key = key()
    alice_commit = f"/test-cases/imports/{alice_preview}/commit"
    assert member_b("POST", a + alice_commit, 404, headers=import_key)["code"] == "RESOURCE_NOT_FOUND"
    member_b("POST", b + alice_commit, 404, headers=import_key)
    alice_import = member_a("POST", a + alice_commit, 201, headers=import_key)
    bob_import = member_b("POST", b + f"/test-cases/imports/{bob_preview}/commit", 201, headers=import_key)
    [alice_fixture] = alice_import["fixtureIds"]
    [bob_fixture] = bob_import["fixtureIds"]
    assert alice_fixture != bob_fixture
    assert member_a("POST", a + alice_commit, 201, headers=import_key) == alice_import
    member_b("POST", a + alice_commit, 404, headers=import_key)
    assert [f["id"] for f in member_b("GET", b + "/test-cases", 200)["items"]] == [bob_fixture]
    revision = member_a("GET", f"/test-cases/{alice_fixture}", 200)["currentRevision"]["id"]
    member_b("GET", f"/test-cases/{bob_fixture}/revisions/{revision}", 404)
    member_b("POST", f"/test-cases/{alice_fixture}/retire", 404)

    alice_known = env(member_a, a, "KNOWN_GOOD")
    bob_known = env(member_b, b, "KNOWN_GOOD")
    bob_candidate = env(member_b, b, "CANDIDATE")
    member_b("PATCH", f"/environments/{alice_known}", 404, {"alias": "different"})
    issue_payload = {"name": "Isolation runner", "environmentIds": [alice_known]}
    forwarded = {"X-Forwarded-Proto": "https"}
    member_b("POST", b + "/agent-enrollments", 404, issue_payload, headers=forwarded)

    def enroll(member, project, environments):
        enrollment = member("POST", project + "/agent-enrollments", 201,
                            {"name": "Isolation runner", "environmentIds": environments}, headers=forwarded)
        return machine(enrollment["enrollmentCredential"], "POST", "/agents/enroll", 201, AGENT)

    alice_agent = enroll(member_a, a, [alice_known, alice_candidate])
    bob_agent = enroll(member_b, b, [bob_known, bob_candidate])
    alice_agent_key = alice_agent["agentCredential"]
    bob_agent_key = bob_agent["agentCredential"]
    member_b("GET", f"/agents/{alice_agent['agentId']}/environments", 404, headers=forwarded)
    machine(bob_agent_key, "POST", "/agents/heartbeat", 404,
            AGENT | {"readiness": [{"environmentId": alice_known, "state": "READY"}]})

    capture_key = key()
    alice_capture = member_a("POST", a + "/baselines", 202,
                             {"environmentId": alice_known, "commitSha": "a"*40, "testbed": TESTBED}, headers=capture_key)
    bob_capture = member_b("POST", b + "/baselines", 202,
                          {"environmentId": bob_known, "commitSha": "b"*40, "testbed": TESTBED}, headers=capture_key)
    alice_baseline, bob_baseline = alice_capture["baselineId"], bob_capture["baselineId"]
    alice_capture_run, bob_capture_run = alice_capture["runId"], bob_capture["runId"]
    task_path = "/agents/tasks"
    machine(bob_agent_key, "POST", task_path + "/claim", 404,
            {"runId": alice_capture_run, "environmentId": bob_known, "capacity": 1})

    def claim(credential, run, environment):
        query = {"runId": run, "environmentId": environment, "capacity": 1}
        deadline = time.monotonic() + 18
        while time.monotonic() < deadline:
            result = machine(credential, "POST", task_path + "/claim", (200, 429), query)
            if tasks := result.get("tasks"):
                [task] = tasks
                assert task["runId"] == run and task["environment"]["id"] == environment
                return task
            time.sleep(1.05)
        raise AssertionError(f"No task was dispatched for run {run}")

    def fence(task):
        return {"attemptNumber": task["attemptNumber"], "leaseVersion": task["leaseVersion"]}

    def observation(task, body):
        return fence(task) | {"outcome": "OBSERVED", "evidenceComplete": True, "testbed": TESTBED,
                              "findings": [], "observation": {"status": 200, "headers": {"content-type": ["application/json"]},
                              "bodyState": "JSON", "body": body, "elapsedMs": 14, "redactedPaths": [], "redactedHeaders": []}}

    def result_path(task):
        return f"{task_path}/{task['taskId']}/result"

    first = claim(alice_agent_key, alice_capture_run, alice_known)
    retry_key = secrets.token_hex(16)
    transient = fence(first) | {"outcome": "EXECUTION_ERROR", "reasonCode": "TRANSIENT_EXECUTOR_FAILURE",
                                "requestState": "NOT_SENT"}
    assert machine(alice_agent_key, "POST", result_path(first), 200, transient, idem=retry_key)["taskState"] == "RETRY_WAIT"
    machine(bob_agent_key, "POST", result_path(first), 404, transient, idem=retry_key)
    bob_work = claim(bob_agent_key, bob_capture_run, bob_known)
    machine(alice_agent_key, "POST", f"{task_path}/{bob_work['taskId']}/heartbeat", 404, fence(bob_work))
    machine(bob_agent_key, "POST", result_path(bob_work), 200, observation(bob_work, {"active": True}), idem=retry_key)
    retried = claim(alice_agent_key, alice_capture_run, alice_known)
    assert retried["taskId"] == first["taskId"] and retried["leaseVersion"] > first["leaseVersion"]
    final = observation(retried, {"active": True})
    machine(alice_agent_key, "POST", result_path(first), 200, final, idem=retry_key)
    machine(bob_agent_key, "POST", result_path(first), 404, final, idem=retry_key)

    def approve(member, baseline):
        route = f"/baselines/{baseline}"
        etag = member("GET", route, 200, response_header="ETag")
        assert member("POST", route + "/approve", 200,
                      {"name": "Known shape", "confirmed": True, "rationale": "Expected health response"},
                      headers=key() | {"If-Match": etag})["approvalStatus"] == "APPROVED"

    approve(member_a, alice_baseline)
    approve(member_b, bob_baseline)
    member_b("GET", f"/baselines/{alice_baseline}/results", 404)
    member_b("POST", f"/baselines/{alice_baseline}/retire", 404)

    alice_ci = member_a("POST", a + "/ci-tokens", 201, {
        "name": "Alice CI", "scopes": ["runs:submit", "runs:read", "agents:bootstrap"],
        "expiresAt": (datetime.datetime.now(datetime.UTC) + datetime.timedelta(hours=1)).isoformat()
    })["credential"]
    alice_replay = {"baselineRevisionId": alice_baseline, "candidateEnvironmentId": alice_candidate,
                    "commitSha": "c"*40, "testbed": TESTBED}
    bob_replay = alice_replay | {"baselineRevisionId": bob_baseline, "candidateEnvironmentId": bob_candidate}
    ci_key = secrets.token_hex(16)
    member_b("POST", "/runs", 404, alice_replay, headers={"Idempotency-Key": ci_key})
    machine(bob_ci, "POST", "/runs", 404, alice_replay, idem=ci_key)
    machine(bob_ci, "POST", "/runs", 404, bob_replay | {"candidateEnvironmentId": alice_candidate}, idem=ci_key)
    evidence_payload = {"fixtureId": alice_fixture, "commitSha": "c"*40, "source": "DIFF", "excerpt": "FIELD_REMOVED"}
    upload = machine(alice_ci, "POST", a + "/run-evidence", 201, evidence_payload, idem=ci_key)["evidenceId"]
    machine(bob_ci, "POST", b + "/run-evidence", 404, evidence_payload, idem=ci_key)
    machine(bob_ci, "POST", "/runs", 404, bob_replay | {"evidenceRefs": [upload]}, idem=ci_key)

    alice_replay |= {"evidenceRefs": [upload]}
    alice_run = machine(alice_ci, "POST", "/runs", 202, alice_replay, idem=ci_key)["runId"]
    bob_run = machine(bob_ci, "POST", "/runs", 202, bob_replay, idem=ci_key)["runId"]
    assert machine(alice_ci, "POST", "/runs", 202, alice_replay, idem=ci_key)["runId"] == alice_run
    machine(bob_ci, "POST", "/runs", 404, alice_replay, idem=ci_key)
    machine(bob_ci, "POST", f"/runs/{alice_run}/agent-enrollments", 404, {"name": "Foreign runner"})
    machine(bob_ci, "POST", f"/agents/{alice_agent['agentId']}/revoke", 404)
    bob_enrollment = machine(bob_ci, "POST", f"/runs/{bob_run}/agent-enrollments", 201, {"name": "Bob CI runner"})
    bob_run_agent = machine(bob_enrollment["enrollmentCredential"], "POST", "/agents/enroll", 201, AGENT)
    bob_run_agent_key = bob_run_agent["agentCredential"]
    alice_task = claim(alice_agent_key, alice_run, alice_candidate)
    bob_task = claim(bob_run_agent_key, bob_run, bob_candidate)
    machine(alice_agent_key, "POST", result_path(alice_task), 200, observation(alice_task, {}), idem=ci_key)
    bob_observation = observation(bob_task, {"active": True})
    machine(bob_run_agent_key, "POST", result_path(bob_task), 200, bob_observation, idem=ci_key)
    machine(bob_ci, "POST", f"/agents/{bob_run_agent['agentId']}/revoke", 204)
    machine(bob_run_agent_key, "POST", result_path(bob_task), 401, bob_observation, idem=ci_key)
    assert machine(alice_ci, "GET", f"/runs/{alice_run}", 200)["verdict"] == "FAIL"
    assert machine(bob_ci, "GET", f"/runs/{bob_run}", 200)["verdict"] == "PASS"
    [alice_case] = machine(alice_ci, "GET", f"/runs/{alice_run}/results", 200)["items"]
    [bob_case] = machine(bob_ci, "GET", f"/runs/{bob_run}/results", 200)["items"]
    assert any(f["finding"]["pointer"] == "/active" for f in alice_case["findings"])

    case_route = f"/results/{alice_case['id']}"
    for path in (f"/runs/{alice_run}", f"/runs/{alice_run}/results", case_route,
                 f"/runs/{alice_run}/report?format=json", f"/runs/{alice_run}/report?format=junit"):
        member_b("GET", path, 404)
        machine(bob_ci, "GET", path, 404)
    member_b("GET", case_route + "/diagnosis", 404)
    member_b("POST", case_route + "/diagnosis", 404, headers=key())
    preview_route = case_route + "/policy-preview"
    draft = {"policy": alice_case["comparisonPolicy"] | {"ignoredPaths": ["/active"]}}
    member_b("POST", preview_route, 404, draft)
    preview = member_a("POST", preview_route, 200, draft)
    assert any(f["pointer"] == "/active" and f["severity"] == "BREAKING" for f in preview["findings"])
    member_b("GET", case_route + "/reviews", 404)
    finding_id = alice_case["findings"][0]["id"]
    review = {"findingId": finding_id, "disposition": "INVESTIGATE", "rationale": "Check the missing field"}
    review_key = key()
    decision = member_a("POST", case_route + "/reviews", 201, review, headers=review_key)
    member_b("POST", case_route + "/reviews", 404, review, headers=review_key)
    member_b("POST", f"/results/{bob_case['id']}/reviews", 404, review, headers=review_key)
    assert member_a("POST", case_route + "/reviews", 201, review, headers=review_key) == decision
    # Uploads get a case-specific evidence ID when linked to a replay.
    evidence_id = sql("SELECT id FROM invariant.evidence_items WHERE run_case_id=:'case_id' AND upload_id=:'upload';",
                      case_id=alice_case["id"], upload=upload)
    assert evidence_id
    evidence_route = f"/evidence/{evidence_id}"
    assert member_a("GET", case_route + evidence_route, 200)["state"] == "AVAILABLE"
    member_b("GET", case_route + evidence_route, 404)
    member_b("GET", f"/results/{bob_case['id']}" + evidence_route, 404)
    member_b("GET", a + "/overview", 404)
    assert member_b("GET", b + "/overview", 200)["verdictCounts"]["failCount"] == 0
    assert member_b("GET", "/runs?commitSha=" + "a"*40, 200)["items"] == []
    page = member_a("GET", "/runs?limit=1", 200)
    assert page["items"][0]["id"] == alice_run and page["nextCursor"]
    cursor = urlencode({"cursor": page["nextCursor"], "limit": 1})
    assert member_a("GET", "/runs?" + cursor, 200)["items"][0]["id"] == alice_capture_run
    assert member_b("GET", "/runs?" + cursor, 400)["code"] == "INVALID_CURSOR"
    assert {run["id"] for run in member_b("GET", "/runs", 200)["items"]} == {bob_capture_run, bob_run}
    report = machine(bob_ci, "GET", f"/runs/{bob_run}/report?format=json", 200)
    assert report["run"]["id"] == bob_run and report["results"][0]["id"] == bob_case["id"]
    junit = machine(bob_ci, "GET", f"/runs/{bob_run}/report?format=junit", 200, raw=True)
    assert ElementTree.fromstring(junit).tag in {"testsuite", "testsuites"} and alice_run.encode() not in junit

    assert sql("UPDATE invariant.run_evidence_retention SET purge_after=clock_timestamp()-interval '1 second' "
               "WHERE project_id=:'project' AND run_id=:'run' RETURNING run_id;",
               project=alice_project, run=alice_run) == alice_run
    deadline = time.monotonic() + 12
    while sql("SELECT purged_at IS NOT NULL FROM invariant.run_evidence_retention WHERE run_id=:'run';", run=alice_run) != "t":
        assert time.monotonic() < deadline, "Retention worker did not purge the expired run"
        time.sleep(.3)
    assert member_a("GET", case_route, 200)["evidenceState"] == "EXPIRED"
    assert member_a("POST", preview_route, 409, draft)["code"] == "POLICY_PREVIEW_UNAVAILABLE"
    assert member_b("GET", f"/results/{bob_case['id']}", 200)["evidenceState"] == "AVAILABLE"
    assert member_a("GET", f"/baselines/{alice_baseline}", 200)["approvalStatus"] == "APPROVED"
    print("FR-00 passed: independent imports, request and cursor scope, agent leases and receipts, "
          "CI replays and exports, evidence access, and background retention.")
