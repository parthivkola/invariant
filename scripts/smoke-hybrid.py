#!/usr/bin/env python3
"""Exercise Kafka-backed capture and replay using HTTPS and the packaged Java agent."""

import concurrent.futures
import hashlib
import http.cookiejar
import json
import os
from pathlib import Path
import ssl
import subprocess
import tempfile
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib import error, request
import uuid

ROOT = Path(__file__).resolve().parents[1]
JAR = ROOT / "agent/target/invariant-agent-0.1.0-SNAPSHOT.jar"
TESTBED = {"seedVersion": "seed-1", "dependencyVersion": "mock-1", "settingsVersion": "dev-1", "concurrency": 1}


class Target(BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def do_GET(self):
        self.server.requests += 1
        body = b"{}" if self.path == "/changed/health" else b'{"active":true}'
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    do_POST = do_GET


def run(server, directory):
    origin = os.environ.get("INVARIANT_BACKEND_URL", "https://localhost:8443")
    context = ssl.create_default_context(cafile=os.environ.get("INVARIANT_TEST_CA"))
    client = request.build_opener(request.HTTPSHandler(context=context),
                                  request.HTTPCookieProcessor(http.cookiejar.CookieJar()))
    agent_client = request.build_opener(request.HTTPSHandler(context=context))
    csrf = {}
    operation = {"agentVersion": "smoke-1", "protocolVersion": 1}
    agents = "/agents"
    tasks = agents + "/tasks"

    def call(path, status, body=None, *, method="POST", token=None, key=None, headers=None, protocol="1"):
        sent = dict(csrf if token is None else {"Authorization": "Bearer " + token,
                                                "X-Agent-Protocol-Version": protocol})
        sent.update(headers or {})
        if key:
            sent["Idempotency-Key"] = key
        data = None
        if body is not None:
            data = json.dumps(body).encode()
            sent["Content-Type"] = "application/json"
        selected = client if token is None else agent_client
        try:
            response = selected.open(request.Request(origin + "/api/v1" + path, data, sent, method=method), timeout=10)
        except error.HTTPError as exc:
            response = exc
        with response:
            payload = response.read()
            value = json.loads(payload) if payload else None
            expected = status if isinstance(status, tuple) else (status,)
            assert response.status in expected, (path, response.status, value)
            return value, response.headers

    def fresh():
        return uuid.uuid4().hex

    def java(*args, secret_env=None, secret=None):
        env = dict(os.environ)
        if secret_env:
            env[secret_env] = secret
        result = subprocess.run(["java", "-jar", str(JAR), *map(str,args)], env=env,
                                capture_output=True, text=True, timeout=20)
        assert result.returncode == 0, result.stderr
        return json.loads(result.stdout)

    login, _ = call("/local-session", 200, {"key": os.environ["INVARIANT_LOCAL_WORKSPACE_KEY"]})
    csrf["X-CSRF-Token"] = login["csrfToken"]
    project, _ = call("/projects", 201, {"name":"Kafka HTTPS smoke","settings":{"mutationsEnabled":True}})
    project_path = f"/projects/{project['id']}"
    known, _ = call(project_path + "/environments", 201, {
        "alias":"known", "role":"KNOWN_GOOD", "allowedHosts":["127.0.0.1"]
    })
    candidate, _ = call(project_path + "/environments", 201, {
        "alias":"candidate", "role":"CANDIDATE", "allowedHosts":["127.0.0.1"]
    })
    health_fixture, _ = call(project_path + "/test-cases", 201, {
        "name":"Health", "request":{"path":"/health"}, "schema":{"type":"object","required":["active"]}
    }, key=fresh())
    fixture_path = f"/test-cases/{health_fixture['id']}"
    enrollment, headers = call(project_path + "/agent-enrollments", 201, {
        "name":"Known-good agent", "environmentIds":[known["id"]]
    })
    assert "no-store" in headers["Cache-Control"]
    persistent = java("enroll",origin,secret_env="INVARIANT_ENROLLMENT_CREDENTIAL",secret=enrollment["enrollmentCredential"])
    token = persistent["agentCredential"]
    call(agents + "/enroll",401,operation,token=enrollment["enrollmentCredential"])
    call(agents + "/heartbeat",401,operation | {"readiness":[]},token=enrollment["enrollmentCredential"])
    call(agents + "/heartbeat",409,operation | {"readiness":[]},token=token,protocol="2")
    heartbeat, _ = call(agents + "/heartbeat",200,operation | {
        "readiness":[{"environmentId":known["id"],"state":"READY"}]
    },token=token)
    assert heartbeat["heartbeatIntervalSeconds"] == 15
    call(tasks + "/claim",404,{"environmentId":candidate["id"],"capacity":1},token=token)
    outside, _ = call("/projects",201,{"name":"Other workspace project"})
    foreign, _ = call(f"/projects/{outside['id']}/environments",201,{
        "alias":"outside","role":"CANDIDATE","allowedHosts":["127.0.0.1"]
    })
    call(tasks + "/claim",404,{"environmentId":foreign["id"],"capacity":1},token=token)

    capture, _ = call(project_path + "/baselines",202,{
        "environmentId":known["id"],"commitSha":"a"*40,"testbed":TESTBED
    },key=fresh())
    if marker := os.environ.get("INVARIANT_TEST_DISPATCH_MARKER"):
        pending, _ = call(tasks + "/claim",200,{"environmentId":known["id"],"capacity":1},token=token)
        assert pending["tasks"] == [], "A task became claimable before Kafka started"
        Path(marker).write_text(capture["runId"])

    until = time.monotonic() + 70
    while True:
        with concurrent.futures.ThreadPoolExecutor(max_workers=3) as pool:
            deliveries = list(pool.map(lambda _: call(tasks + "/claim",(200,429),
                {"environmentId":known["id"],"capacity":1},token=token)[0],range(3)))
        claims = [task for delivery in deliveries for task in delivery.get("tasks",[])]
        if claims:
            assert len(claims) == 1
            break
        assert time.monotonic() < until, "Kafka never made the capture claimable"
        time.sleep(0.5)
    claim = claims[0]
    assert claim["runId"] == capture["runId"] and claim["attemptNumber"] == 1
    same_run, _ = call(tasks + "/claim",200,{"environmentId":known["id"],"capacity":1},token=token)
    assert same_run["tasks"] == []
    task = tasks + "/" + claim["taskId"]
    fence = {"attemptNumber": claim["attemptNumber"], "leaseVersion":claim["leaseVersion"]}
    call(task + "/heartbeat",409,fence | {"leaseVersion":99},token=token)
    renewed, _ = call(task + "/heartbeat",200,fence,token=token)
    assert renewed["leaseExpiresAt"] >= claim["leaseExpiresAt"]
    claim["leaseExpiresAt"] = renewed["leaseExpiresAt"]

    mapping = directory / "mapping.json"
    config = lambda env: {"targets":{env:{"baseUrl":f"http://127.0.0.1:{server.server_port}",
                                           "allowPrivate":True,"testbed":TESTBED}}}
    mapping.write_text(json.dumps(config(known["id"])))
    active, _ = call(f"/runs/{capture['runId']}",200,method="GET")
    assert active["progress"]["cases"] == {"total":1,"completed":0,"successful":0,"errored":0}
    assert active["progress"]["tasks"]["running"] == 1
    claim_file = directory / "claim.json"
    claim_file.write_text(json.dumps(claim))
    payload = java("execute",claim_file,mapping)
    idem = fresh()
    call(task + "/result",409,payload | {"leaseVersion":99},token=token,key=idem)
    receipt, _ = call(task + "/result",200,payload,token=token,key=idem)
    assert call(task + "/result",200,payload,token=token,key=idem)[0] == receipt
    call(task + "/result",409,payload,token=token,key=fresh())
    assert server.requests == 1

    baseline = f"/baselines/{capture['baselineId']}"
    _, current = call(baseline,200,method="GET")
    approved, _ = call(baseline + "/approve",200,{"name":"Approved health","rationale":"Match expected body","confirmed":True},
                       key=fresh(),headers={"If-Match":current["ETag"]})
    assert approved["approvalStatus"] == "APPROVED"

    def schedule(reference=capture["baselineId"], testbed=TESTBED):
        replay, _ = call("/runs",202,{"baselineRevisionId":reference,
                                       "candidateEnvironmentId":candidate["id"],"commitSha":"b"*40,"testbed":testbed},key=fresh())
        return replay["runId"]

    def scoped_agent(run_id):
        enrollment, _ = call(f"/runs/{run_id}/agent-enrollments",201,{"name":"Replay agent"})
        return java("enroll",origin,secret_env="INVARIANT_ENROLLMENT_CREDENTIAL",
                    secret=enrollment["enrollmentCredential"])

    def persistent_agent(environment):
        enrollment, _ = call(project_path + "/agent-enrollments",201,{"name":"Project runner","environmentIds":[environment]})
        return java("enroll",origin,secret_env="INVARIANT_ENROLLMENT_CREDENTIAL",
                    secret=enrollment["enrollmentCredential"])

    def await_claim(run_id, secret, environment=candidate["id"], wait=12):
        until = time.monotonic() + wait
        while time.monotonic() < until:
            items, headers = call(tasks + "/claim",(200,429),{"runId":run_id,"environmentId":environment,"capacity":1},
                                  token=secret)
            if items.get("tasks"):
                return items["tasks"][0]
            time.sleep(int(headers.get("Retry-After", "0")) or .4)
        raise AssertionError("Expected a ready task")

    def case_results(run_id):
        return call(f"/runs/{run_id}/results",200,method="GET")[0]["items"]

    def fence_for(lease):
        return {"attemptNumber":lease["attemptNumber"],"leaseVersion":lease["leaseVersion"]}

    def execute(lease, path_prefix="", testbed=TESTBED):
        targets = config(lease["environment"]["id"])
        target = targets["targets"][lease["environment"]["id"]]
        target["baseUrl"] += path_prefix
        target["testbed"] = testbed
        if testbed.get("isolationConfirmed") and testbed.get("resetConfirmed"):
            target["allowMutations"] = True
        mapping.write_text(json.dumps(targets))
        claim_file.write_text(json.dumps(lease))
        return java("execute",claim_file,mapping)

    def submit(lease, secret, payload, key=None):
        route = tasks + "/" + lease["taskId"]
        return call(route + "/result",200,payload,token=secret,key=key or fresh())[0]

    replay = schedule()
    enroll_path = f"/runs/{replay}/agent-enrollments"
    scoped, _ = call(enroll_path,201,{"name":"Replay agent"})
    replaced = java("enroll",origin,secret_env="INVARIANT_ENROLLMENT_CREDENTIAL",secret=scoped["enrollmentCredential"])
    rotated, _ = call(enroll_path,201,{"name":"Replacement agent"})
    call(agents + "/heartbeat",401,operation | {"readiness":[]},token=replaced["agentCredential"])
    candidate_agent = java("enroll",origin,secret_env="INVARIANT_ENROLLMENT_CREDENTIAL",
                           secret=rotated["enrollmentCredential"])
    candidate_token = candidate_agent["agentCredential"]
    call(tasks + "/claim",404,{"environmentId":candidate["id"],"capacity":1},token=candidate_token)
    call(task + "/result",404,payload,token=candidate_token,key=idem)
    mapping.write_text(json.dumps(config(candidate["id"])))
    journal = directory / "pending.json"
    for _ in range(20):
        replay_result = java("poll",origin,candidate["id"],mapping,journal,replay,
                             secret_env="INVARIANT_AGENT_CREDENTIAL",secret=candidate_token)
        if "receiptId" in replay_result:
            break
        time.sleep(0.5)
    assert replay_result.get("taskState") == "SUCCEEDED" and not journal.exists(), replay_result
    replay_view, _ = call(f"/runs/{replay}",200,method="GET")
    assert replay_view["verdict"] == "PASS" and server.requests == 2
    agents_by_id = {item["id"]: item for item in replay_view["agents"]}
    assert agents_by_id[candidate_agent["agentId"]]["activeLeases"] == 0
    assert agents_by_id[replaced["agentId"]]["state"] == "REVOKED"

    assert replay_view["progress"]["cases"] == {"total":1,"completed":1,"successful":1,"errored":0}
    assert replay_view["progress"]["tasks"]["succeeded"] == 1

    # The shell harness can stop Redis after this progress read and resume the same run.
    if signal_dir := os.environ.get("INVARIANT_TEST_REDIS_HANDOFF"):
        signal_dir = Path(signal_dir)
        (signal_dir / "ready").write_text(f"{project['id']}:{replay}")
        until = time.monotonic() + 20
        while not (signal_dir / "offline").exists() and time.monotonic() < until:
            time.sleep(.15)
        assert (signal_dir / "offline").exists()
        fallback, _ = call(f"/runs/{replay}",200,method="GET")
        assert fallback["progress"] == replay_view["progress"] and fallback["verdict"] == "PASS"
        print("Redis outage: run progress and verdict returned from PostgreSQL.")

    # Change the fixture after approval. A real candidate regression still uses the original schema.
    _, fixture_headers = call(fixture_path,200,method="GET")
    call(fixture_path + "/revisions",201,{"name":"Health","request":{"path":"/ready"},"schema":True},
         key=fresh(),headers={"If-Match":fixture_headers["ETag"]})
    broken = schedule()
    broken_token = scoped_agent(broken)["agentCredential"]
    broken_claim = await_claim(broken,broken_token)
    assert broken_claim["fixtureRevision"]["request"]["path"] == "/health"
    submit(broken_claim,broken_token,execute(broken_claim,"/changed"))
    view, _ = call(f"/runs/{broken}",200,method="GET")
    assert view["status"] == "COMPLETED" and view["verdict"] == "FAIL"
    [case] = case_results(broken)
    assert case["state"] == "SUCCEEDED" and any(item["finding"]["pointer"] == "/active"
        and item["finding"]["ruleId"] == "SCHEMA_VIOLATION" for item in case["findings"])

    # Drop an agent after its claim. Keep working on other runs while its read-only lease expires.
    disconnected = schedule()
    idle_token = persistent_agent(candidate["id"])["agentCredential"]
    lost = await_claim(disconnected,idle_token)

    retried_run = schedule()
    retry_token = scoped_agent(retried_run)["agentCredential"]
    initial = await_claim(retried_run,retry_token)
    retry_route = tasks + "/" + initial["taskId"]
    transient = fence_for(initial) | {"outcome":"EXECUTION_ERROR","reasonCode":"TRANSIENT_EXECUTOR_FAILURE",
                                    "requestState":"NOT_SENT"}
    retry_key = fresh()
    prior_receipt = submit(initial,retry_token,transient,retry_key)
    assert prior_receipt["taskState"] == "RETRY_WAIT"
    waiting, _ = call(f"/runs/{retried_run}",200,method="GET")
    assert waiting["progress"]["cases"]["completed"] == 0 and waiting["progress"]["tasks"]["retryWait"] == 1
    following = await_claim(retried_run,retry_token)
    assert following["taskId"] == initial["taskId"] and following["attemptNumber"] == 2
    assert following["leaseVersion"] > initial["leaseVersion"]
    call(retry_route + "/heartbeat",409,fence_for(initial),token=retry_token)
    assert submit(initial,retry_token,transient,retry_key) == prior_receipt
    second = transient | fence_for(following)
    assert submit(following,retry_token,second)["taskState"] == "RETRY_WAIT"
    final = await_claim(retried_run,retry_token)
    assert final["attemptNumber"] == 3
    assert submit(final,retry_token,transient | fence_for(final))["taskState"] == "TERMINAL_ERROR"
    exhausted, _ = call(f"/runs/{retried_run}",200,method="GET")
    assert exhausted["verdict"] == "ERROR" and exhausted["progress"]["cases"]["errored"] == 1
    [case] = case_results(retried_run)
    assert [a["state"] for a in case["attempts"]] == ["EXECUTION_ERROR"] * 3
    assert all(a["durationMs"] >= 0 and a["requestState"] == "NOT_SENT" for a in case["attempts"])

    # Remove a project binding under an active lease and verify that re-adding scope cannot revive it.
    rebound = schedule()
    routing_agent = persistent_agent(candidate["id"])
    routing_token = routing_agent["agentCredential"]
    first_route = await_claim(rebound,routing_token)
    bindings_path = f"/agents/{routing_agent['agentId']}/environments"
    _, binding = call(bindings_path,200,method="GET")
    _, removed = call(bindings_path,200,{"environmentIds":[]},method="PUT",headers={"If-Match":binding["ETag"]})
    task_path = tasks + "/" + first_route["taskId"]
    call(task_path + "/heartbeat",404,fence_for(first_route),token=routing_token)
    call(bindings_path,412,{"environmentIds":[candidate["id"]]},method="PUT",headers={"If-Match":binding["ETag"]})
    call(bindings_path,200,{"environmentIds":[candidate["id"]]},method="PUT",headers={"If-Match":removed["ETag"]})
    call(task_path + "/heartbeat",409,fence_for(first_route),token=routing_token)
    new_route = await_claim(rebound,routing_token)
    assert new_route["leaseVersion"] > first_route["leaseVersion"]
    submit(new_route,routing_token,execute(new_route))
    [case] = case_results(rebound)
    assert case["attempts"][0]["reasonCode"] == "AGENT_BINDING_REMOVED"

    # Abandon a mutation after it reaches the mock. Lease expiry must settle it without a retry.
    _, current_fixture = call(fixture_path,200,method="GET")
    call(fixture_path + "/retire",204,headers={"If-Match":current_fixture["ETag"]})
    mutation_fixture, _ = call(project_path + "/test-cases",201,{
        "name":"Isolated write","request":{"method":"POST","path":"/health"}
    },key=fresh())
    isolated = TESTBED | {"resetConfirmed":True,"isolationConfirmed":True}
    mutation_capture, _ = call(project_path + "/baselines",202,{"environmentId":known["id"],"commitSha":"c"*40,
                                                                 "testbed":isolated},key=fresh())
    mutation_lease = await_claim(mutation_capture["runId"],token,known["id"])
    observed_mutation = execute(mutation_lease,testbed=isolated)
    assert observed_mutation["outcome"] == "OBSERVED" and observed_mutation["evidenceComplete"], observed_mutation
    submit(mutation_lease,token,observed_mutation)
    mutation_baseline = f"/baselines/{mutation_capture['baselineId']}"
    _, etag = call(mutation_baseline,200,method="GET")
    call(mutation_baseline + "/approve",200,{"name":"Isolated write","confirmed":True,"rationale":"Approved mock evidence"},
         key=fresh(),headers={"If-Match":etag["ETag"]})
    mutation = schedule(mutation_capture["baselineId"],isolated)
    mutator = scoped_agent(mutation)
    acted = await_claim(mutation,mutator["agentCredential"])
    dropped = execute(acted,testbed=isolated)
    assert dropped["outcome"] == "OBSERVED"
    recovering_token = persistent_agent(candidate["id"])["agentCredential"]
    recovered = await_claim(disconnected,recovering_token,wait=48)
    assert recovered["taskId"] == lost["taskId"] and recovered["leaseVersion"] > lost["leaseVersion"]
    call(tasks + "/" + lost["taskId"] + "/heartbeat",409,fence_for(lost),token=idle_token)
    # Restart a worker with the result it saved before losing its lease.
    mapping = directory / "restarted-targets.json"
    mapping.write_text(json.dumps(config(candidate["id"])))
    journal = directory / "stale-result.json"
    journal.touch(mode=0o600)
    scope = "\n".join([origin.rstrip("/") + "/api/v1", idle_token, candidate["id"], disconnected])
    journal.write_text(json.dumps({
        "taskId": lost["taskId"], "key": str(uuid.uuid4()), "scope": hashlib.sha256(scope.encode()).hexdigest(),
        "result": fence_for(lost) | {"outcome": "EXECUTION_ERROR", "reasonCode": "TRANSIENT_EXECUTOR_FAILURE",
                                    "requestState": "NOT_SENT"}
    }))
    assert java("poll", origin, candidate["id"], mapping, journal, disconnected,
                secret_env="INVARIANT_AGENT_CREDENTIAL", secret=idle_token) == {"claimed": False}
    assert not journal.exists()
    submit(recovered,recovering_token,execute(recovered))
    [case] = case_results(disconnected)
    first_attempt, second_attempt = case["attempts"]
    assert first_attempt["state"] == "LEASE_LOST" and first_attempt["reasonCode"] == "LEASE_LOST"
    assert second_attempt["state"] == "OBSERVED" and second_attempt["attemptNumber"] == 2
    assert first_attempt["agentId"] != second_attempt["agentId"]
    assert call(f"/runs/{disconnected}",200,method="GET")[0]["verdict"] == "PASS"
    print("PASS: A replacement agent recovered the same safe task under a higher fence and the stale lease was rejected.")

    # On the same target, complete two distinct cases from a single capture one at a time.
    mutation_fixture_path = f"/test-cases/{mutation_fixture['id']}"
    _, cover = call(mutation_fixture_path,200,method="GET")
    call(mutation_fixture_path + "/retire",204,headers={"If-Match":cover["ETag"]})
    for suffix in ("one","two"):
        call(project_path + "/test-cases",201,{"name":f"Health {suffix}","request":{"path":f"/{suffix}"}},key=fresh())
    progress_capture, _ = call(project_path + "/baselines",202,{
        "environmentId":known["id"],"commitSha":"d"*40,"testbed":TESTBED
    },key=fresh())
    progress_run = progress_capture["runId"]
    for completed in (1,2):
        mark = await_claim(progress_run,token,known["id"])
        submit(mark,token,execute(mark))
        progress, _ = call(f"/runs/{progress_run}",200,method="GET")
        assert progress["progress"]["cases"] == {"total":2,"completed":completed,"successful":completed,"errored":0}
        assert progress["progress"]["tasks"]["succeeded"] == completed
    assert call(task + "/result",200,payload,token=token,key=idem)[0] == receipt

    before = server.requests
    stop_by = time.monotonic() + 45
    while True:
        no_replay, _ = call(f"/runs/{mutation}",200,method="GET")
        if no_replay["status"] == "ERROR":
            break
        assert time.monotonic() < stop_by, "Abandoned mutation did not settle"
        time.sleep(.5)
    assert no_replay["verdict"] == "ERROR" and no_replay["progress"]["tasks"]["terminalError"] == 1
    [case] = case_results(mutation)
    [attempt] = case["attempts"]
    assert attempt["state"] == "LEASE_LOST" and attempt["reasonCode"] == "LEASE_LOST"
    assert attempt["requestState"] == "MAY_HAVE_REACHED_TARGET"
    call(tasks + "/" + acted["taskId"] + "/result",409,dropped,token=mutator["agentCredential"],key=fresh())
    no_claim, _ = call(tasks + "/claim",200,{"runId":mutation,"environmentId":candidate["id"],"capacity":1},
                       token=mutator["agentCredential"])
    assert no_claim["tasks"] == [] and server.requests == before
    print("PASS: Expired mutation lease settled as ERROR with one attempt and rejected its late result.")

    if signal_dir:
        # Use a fresh identity to measure the conservative PostgreSQL quota with Redis still down.
        quota = persistent_agent(candidate["id"])["agentCredential"]
        ping, _ = call(agents + "/heartbeat",200,operation | {"readiness":[]},token=quota)
        from datetime import datetime
        seconds = datetime.fromisoformat(ping["serverTime"]).timestamp()
        if seconds % 10 > 3:
            time.sleep(10 - seconds % 10 + .1)
        replies = [call(tasks + "/claim",(200,429),{"runId":replay,"environmentId":candidate["id"],"capacity":1},
                        token=quota) for _ in range(26)]
        limited = [(body,headers) for body,headers in replies if body.get("code") == "RATE_LIMITED"]
        assert len(limited) == 2 and all(int(headers["Retry-After"]) > 0 for _,headers in limited), limited

    call(f"/agents/{persistent['agentId']}/revoke",204)
    call(agents + "/heartbeat",401,operation | {"readiness":[]},token=token)
    print("Hybrid smoke passed: pinned replay, scope fencing, recovered lease, bounded retries, attempt history and mutation safety.")


if __name__ == "__main__":
    if not JAR.is_file():
        raise SystemExit("Build the agent with ./mvnw verify first.")
    with ThreadingHTTPServer(("127.0.0.1",0),Target) as server, tempfile.TemporaryDirectory() as directory:
        server.requests = 0
        threading.Thread(target=server.serve_forever,daemon=True).start()
        try:
            run(server,Path(directory))
        finally:
            server.shutdown()
