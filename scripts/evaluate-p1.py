#!/usr/bin/env python3
"""Test P1 with a disposable workspace. Never point this script at the hosted pilot."""
import argparse
from collections import Counter
from contextlib import contextmanager
import http.cookiejar
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
import subprocess
import tempfile
import threading
import time
from urllib import error, request
import uuid

ROOT = Path(__file__).resolve().parents[1]
JAR = ROOT / "agent/target/invariant-agent-0.1.0-SNAPSHOT.jar"
TESTBED = {"seedVersion": "held-out-1", "dependencyVersion": "mock-1", "settingsVersion": "loopback-1", "concurrency": 1}
DIAGNOSIS_CASES = json.loads((ROOT/"evaluation/held-out-diagnosis.json").read_text())
STUB_LABELS = {case["signal"]:case["label"] for case in DIAGNOSIS_CASES}


class Workspace:
    def __init__(self):
        self.origin = os.environ.get("INVARIANT_BACKEND_URL", "http://127.0.0.1:18059")
        if not self.origin.startswith("http://127.0.0.1:"):
            raise SystemExit("Use a disposable loopback workspace with dispatch disabled.")
        self.client = request.build_opener(request.HTTPCookieProcessor(http.cookiejar.CookieJar()))
        self.headers = {}
        login, _ = self.call("POST", "/local-session", 200, {"key": os.environ["INVARIANT_LOCAL_WORKSPACE_KEY"]})
        self.headers["X-CSRF-Token"] = login["csrfToken"]

    def call(self, method, path, expected, payload=None, *, key=None, tag=None):
        headers = dict(self.headers)
        if key:
            headers["Idempotency-Key"] = key
        if tag:
            headers["If-Match"] = tag
        data = None
        if payload is not None:
            headers["Content-Type"] = "application/json"
            data = json.dumps(payload).encode()
        try:
            response = self.client.open(request.Request(self.origin + "/api/v1" + path, data, headers, method=method), timeout=10)
        except error.HTTPError as failure:
            response = failure
        with response:
            raw = response.read()
            assert response.status in (expected if isinstance(expected, tuple) else (expected,)), (path, response.status, raw)
            return json.loads(raw) if raw else None, response.headers

    def write(self, path, payload=None, status=201, *, key=None, tag=None):
        return self.call("POST", path, status, payload, key=key or uuid.uuid4().hex, tag=tag)[0]

    def read(self, path):
        return self.call("GET", path, 200)[0]

    def project(self, name, settings=None):
        project = self.write("/projects", {"name": name, "settings": settings or {}})
        path = f"/projects/{project['id']}"
        environments = [self.write(path+"/environments", {"alias": alias, "role": role, "allowedHosts": ["127.0.0.1"]})["id"]
                        for alias, role in [("Known", "KNOWN_GOOD"), ("Candidate", "CANDIDATE")]]
        return path, *environments

    def configure_provider(self, project_path):
        """Use the public write-only settings API so evaluation follows normal BYOK handling."""
        names = ("INVARIANT_EVAL_PROVIDER_NAME", "INVARIANT_EVAL_PROVIDER_ENDPOINT",
                 "INVARIANT_EVAL_MODEL", "INVARIANT_EVAL_API_KEY_FILE")
        missing = [name for name in names if not os.environ.get(name)]
        if missing:
            raise SystemExit("Live diagnosis needs these environment settings: " + ", ".join(missing))
        key_file = Path(os.environ[names[3]]).expanduser()
        api_key = key_file.read_text().strip()
        if not api_key:
            raise SystemExit("The configured diagnosis key file is empty.")
        path = project_path + "/llm-settings"
        _, headers = self.call("GET", path, 200)
        self.call("PUT", path, 200, {
            "providerName": os.environ[names[0]],
            "endpointUrl": os.environ[names[1]],
            "model": os.environ[names[2]],
            "apiKey": api_key,
        }, tag=headers["ETag"])

    def approve(self, capture):
        path = f"/baselines/{capture['baselineId']}"
        _, headers = self.call("GET", path, 200)
        self.write(path+"/approve", {"name": "Held-out reference", "rationale": "Verified evaluation reference", "confirmed": True},
                   200, tag=headers["ETag"])

    def settle(self, run, payload):
        route = f"/local-execution/runs/{run}"
        while True:
            claim, _ = self.call("POST", route+"/claim", (200,204))
            if claim is None:
                break
            result = payload(claim)
            self.write(route+f"/tasks/{claim['taskId']}/result", result, 200)
        return self.read(f"/runs/{run}")

    def cases(self, run):
        return self.read(f"/runs/{run}/results?limit=100")["items"]

    def diagnose(self, result, key=None):
        path = f"/results/{result}/diagnosis"
        self.write(path, None, 202, key=key)
        until = time.monotonic()+25
        while time.monotonic() < until:
            state = self.read(path)
            if state["status"] not in ("QUEUED","RUNNING"):
                return state
            time.sleep(0.25)
        raise AssertionError("Diagnosis did not settle")


def safe_payload(claim, body, *, status=200, state="JSON", headers=None, conditions=TESTBED):
    selected = {"content-type": ["application/json"]} | (headers or {})
    observation = {"status": status, "headers": selected, "bodyState": state, "elapsedMs": 14,
                   "redactedPaths": [], "redactedHeaders": []}
    if state == "JSON":
        observation["body"] = body
    return {"attemptNumber": claim["attemptNumber"], "leaseVersion": claim["leaseVersion"], "outcome": "OBSERVED",
            "observation": observation, "evidenceComplete": True, "testbed": conditions, "evidenceIssues": [], "findings": []}


def quality(api):
    cases = json.loads((ROOT/"evaluation/held-out-comparison.json").read_text())
    api_path, known, candidate = api.project("Held-out comparison")
    for index, case in enumerate(cases):
        policy = case.get("policy", {}) | ({"comparedHeaders": ["x-evaluation"]} if "header" in case else {})
        fixture = {"name": str(index), "request": {"path": f"/case-{index}"}, "policy": policy}
        if "schema" in case:
            fixture["schema"] = case["schema"]
        api.write(api_path+"/test-cases", fixture)

    def result(claim):
        case = cases[int(claim["fixtureRevision"]["request"]["path"].removeprefix("/case-"))]
        capture = claim["mode"] == "CAPTURE"
        return safe_payload(claim, case["before" if capture else "after"],
                            status=200 if capture else case.get("status",200),
                            state="JSON" if capture else case.get("state","JSON"),
                            headers={"x-evaluation": [case["header"]["from" if capture else "to"]]} if "header" in case else None)

    capture = api.write(api_path+"/baselines", {"environmentId": known, "commitSha": "1"*40, "testbed": TESTBED}, 202)
    assert api.settle(capture["runId"],result)["status"] == "COMPLETED"
    api.approve(capture)
    replay = api.write("/runs", {"baselineRevisionId": capture["baselineId"], "candidateEnvironmentId": candidate,
                                 "commitSha": "2"*40, "testbed": TESTBED}, 202)
    assert api.settle(replay["runId"],result)["verdict"] == "FAIL"
    totals, per_category, failures = Counter(), {}, []
    for observed in api.cases(replay["runId"]):
        i = int(observed["name"])
        expected = cases[i]
        verdict = observed["verdict"]
        label = {("breaking","FAIL"): "tp", ("breaking","PASS"): "fn",
                 ("nonbreaking","FAIL"): "fp", ("nonbreaking","PASS"): "tn"}.get((expected["label"],verdict), "unclassified")
        totals[label] += 1
        per_category.setdefault(expected["category"],Counter())[label] += 1
        if label not in ("tp","tn"):
            failures.append({"case": i, "verdict": verdict, "label": expected["label"]})
    precision = totals["tp"] / (totals["tp"] + totals["fp"])
    recall = totals["tp"] / (totals["tp"] + totals["fn"])
    return {"counts": dict(totals), "categories": per_category, "errors": failures, "precision": precision, "recall": recall,
            "f1": 2*precision*recall/(precision+recall)}


class Target(BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def do_GET(self):
        if self.path.startswith("/slow/"):
            time.sleep(0.16)
        body = b"{}" if self.path.startswith("/broken/") else b'{"active":true}'
        self.send_response(200)
        self.send_header("Content-Type","application/json")
        self.send_header("Content-Length",str(len(body)))
        self.end_headers()
        self.wfile.write(body)


class Stub(BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def do_POST(self):
        assert self.path == "/openai/v1/chat/completions"
        assert self.headers["Authorization"] == "Bearer local-test"
        msg = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        items = json.loads(msg["messages"][1]["content"])
        assert "canary" not in msg["messages"][1]["content"]
        assert all(set(item) == {"id","source","signal"} for item in items)
        self.server.calls += 1
        if self.server.mode == "offline":
            self.send_error(503)
            return
        evidence = next((item for item in items if "eventCode" in item["signal"]), None)
        signal = evidence["signal"]["eventCode"] if evidence else "INSUFFICIENT_EVIDENCE"
        answer = {"cause": STUB_LABELS.get(signal,signal),
                  "confidence": "MEDIUM", "evidenceIds": [evidence["id"]] if evidence else []}
        if self.server.mode == "invalid":
            answer["evidenceIds"] = [str(uuid.uuid4())]
        data = json.dumps({"choices":[{"message":{"content":json.dumps(answer)}}]}).encode()
        self.send_response(200)
        self.send_header("Content-Length",str(len(data)))
        self.end_headers()
        self.wfile.write(data)


@contextmanager
def server(handler, port=0):
    with ThreadingHTTPServer(("127.0.0.1",port),handler) as instance:
        instance.mode = "normal"
        instance.calls = 0
        thread = threading.Thread(target=instance.serve_forever,daemon=True)
        thread.start()
        try:
            yield instance
        finally:
            instance.shutdown()
            thread.join()


def latency(api, directory, provider):
    path, known, candidate = api.project("Repeated latency and linked diagnosis", {"diagnosisEnabled": True})
    if provider is None:
        api.configure_provider(path)
    fixture = api.write(path+"/test-cases", {"name":"Health","request":{"path":"/health"},
                                          "schema":{"required":["active"],"type":"object"}})
    phases = []
    with server(Target) as target:
        def actual(prefix):
            def execute(claim):
                phases.append(claim["samplePhase"])
                claim_path = directory/"claim.json"
                config_path = directory/"local.json"
                claim_path.write_text(json.dumps(claim))
                config_path.write_text(json.dumps({"targets":{claim["environment"]["id"]: {
                    "baseUrl":f"http://127.0.0.1:{target.server_port}{prefix}", "allowPrivate":True, "testbed": TESTBED}}}))
                process = subprocess.run(["java","-jar",str(JAR),"execute",str(claim_path),str(config_path)],
                                         check=True,capture_output=True,text=True,timeout=10)
                payload = json.loads(process.stdout)
                assert payload["outcome"] == "OBSERVED", payload
                return payload
            return execute
        capture = api.write(path+"/baselines", {"environmentId":known,"commitSha":"1"*40,"testbed": TESTBED,
                                               "measureLatency":True},202)
        api.settle(capture["runId"],actual(""))
        assert phases == ["FUNCTIONAL","WARM_UP"] + ["MEASURED"] * 10, phases
        api.approve(capture)

        def replay(commit, **extra):
            return api.write("/runs", {"baselineRevisionId":capture["baselineId"],"candidateEnvironmentId":candidate,
                                       "commitSha":commit,"testbed":TESTBED, **extra},202)["runId"]

        warning = replay("2"*40, measureLatency=True)
        assert api.settle(warning,actual("/slow"))["verdict"] == "PASS"
        item, = api.cases(warning)
        observed = item["latency"]
        assert observed["status"] == "COMPARABLE" and observed["candidateSampleCount"] == observed["baselineSampleCount"] == 10
        assert any(f["finding"]["ruleId"] == "MEDIAN_LATENCY_REGRESSION" and f["finding"]["severity"] == "WARNING"
                   for f in item["findings"]), observed
        assert api.read(path+"/trends")["points"][0]["resultId"] == item["id"]

        commit = "3"*40
        attach = {"fixtureId":fixture["id"],"source":"DIFF","commitSha":commit,"excerpt":"FIELD_REMOVED"}
        api.write(path+"/run-evidence", attach | {"excerpt":"raw credential canary"},422)
        upload_key = uuid.uuid4().hex
        uploaded = api.write(path+"/run-evidence",attach,key=upload_key)
        assert api.write(path+"/run-evidence",attach,key=upload_key) == uploaded
        api.write("/runs", {"baselineRevisionId":capture["baselineId"],"candidateEnvironmentId":candidate,
                            "commitSha":"4"*40,"testbed":TESTBED,"evidenceRefs":[uploaded["evidenceId"]]},404)
        breaking = replay(commit, evidenceRefs=[uploaded["evidenceId"]])
        assert api.settle(breaking,actual("/broken"))["verdict"] == "FAIL"
        result, = api.cases(breaking)
        assert any(f["finding"]["pointer"] == "/active" for f in result["findings"])
        if provider:
            key = uuid.uuid4().hex
            diagnosis = api.diagnose(result["id"], key)
            assert diagnosis["status"] == "COMPLETED", diagnosis
            assert api.write(f"/results/{result['id']}/diagnosis",status=202,key=key) == diagnosis
            citation = diagnosis["output"]["evidenceIds"][0]
            assert api.read(f"/results/{result['id']}/evidence/{citation}")["content"]["eventCode"] == "FIELD_REMOVED"
            api.call("GET",f"/results/{item['id']}/evidence/{citation}",404)
            for mode in ("invalid","offline"):
                provider.mode = mode
                assert api.diagnose(result["id"])["status"] == "ERROR"
            provider.mode = "normal"
        assert api.read("/runs/"+breaking)["verdict"] == "FAIL"
        project, headers = api.call("GET",path,200)
        api.call("PATCH",path,200,{"settings":project["settings"] | {"latencyGateEnabled":True}},tag=headers["ETag"])

        # Construct timing samples to check gate boundaries independently of JVM and clock jitter.
        def fixed(candidate_ms, incomplete=False):
            def populate(claim):
                result = safe_payload(claim,{"active": True})
                if incomplete and claim["samplePhase"] == "MEASURED":
                    result["evidenceComplete"] = False
                result["observation"]["elapsedMs"] = candidate_ms
                return result
            return populate

        gated = replay("4"*40)
        assert api.settle(gated,fixed(600))["verdict"] == "FAIL"
        unavailable = replay("5"*40)
        assert api.settle(unavailable,fixed(600,True))["verdict"] == "INCONCLUSIVE"
        return {"advisory_latency":observed,"gated_regression":"FAIL","incomplete_gated_latency":"INCONCLUSIVE",
                "required_field":"/active","provider_stub":bool(provider)}


def diagnosis_eval(api, provider, interval):
    path, known, candidate = api.project("Held-out diagnosis", {"diagnosisEnabled":True})
    if provider is None:
        api.configure_provider(path)
    cases = DIAGNOSIS_CASES + [None,None]
    refs = []
    for index, scenario in enumerate(cases):
        fixture = api.write(path+"/test-cases", {"name":str(index),"request":{"path":f"/diagnose-{index}"}})
        if scenario:
            refs.append(api.write(path+"/run-evidence", {"fixtureId":fixture["id"],"commitSha":"6"*40,
                    "source":scenario["source"],"excerpt":scenario["signal"]})["evidenceId"])
    capture = api.write(path+"/baselines", {"environmentId":known,"commitSha":"5"*40,"testbed":TESTBED},202)
    api.settle(capture["runId"],lambda claim: safe_payload(claim,{"active":True}))
    api.approve(capture)
    replay = api.write("/runs", {"baselineRevisionId":capture["baselineId"],"candidateEnvironmentId":candidate,
                               "commitSha":"6"*40,"testbed":TESTBED,"evidenceRefs":refs},202)
    def failed(claim):
        index = int(claim["fixtureRevision"]["name"])
        if cases[index] is None:
            return {"attemptNumber":claim["attemptNumber"],"leaseVersion":claim["leaseVersion"],
                    "outcome":"EXECUTION_ERROR","reasonCode":"TARGET_POLICY_DENIED","requestState":"NOT_SENT"}
        return safe_payload(claim,{"active":True},status=500)
    assert api.settle(replay["runId"],failed)["verdict"] == "FAIL"
    records = []
    provider_calls = provider.calls if provider else None
    last_provider_request = None
    for case in api.cases(replay["runId"]):
        scenario = cases[int(case["name"])]
        label = scenario["label"] if scenario else None
        if provider is None and scenario is not None:
            if last_provider_request is not None:
                time.sleep(max(0, interval - (time.monotonic() - last_provider_request)))
            last_provider_request = time.monotonic()
        answer = api.diagnose(case["id"])
        output = answer.get("output",{})
        cited = [api.read(f"/results/{case['id']}/evidence/{ref}") for ref in output.get("evidenceIds",[])]
        records.append({"expected":label,"inferred":output.get("suspectedCause"),"status":answer["status"],
                        "metadata":answer.get("modelMetadata"),"reason":answer.get("reasonCode"),"citations":len(cited),
                        "valid_citations":sum(row["state"]=="AVAILABLE" for row in cited),
                        "supporting_citations":sum(scenario is not None and row.get("content",{}).get("eventCode")==scenario["signal"] for row in cited)})
    if provider:
        assert provider.calls-provider_calls == 20
    total_citations = sum(row["citations"] for row in records)
    return {"provider":"protocol stub" if provider else os.environ["INVARIANT_EVAL_PROVIDER_NAME"], "scenarios":records,
            "top1":sum(row["expected"]==row["inferred"] for row in records if row["expected"])/len(DIAGNOSIS_CASES),
            "evidence_validity":sum(row["valid_citations"] for row in records)/total_citations if total_citations else None,
            "unsupported_claims":sum(row["inferred"] is not None and not row["supporting_citations"] for row in records),
            "evidence_free_abstentions":sum(row["expected"] is None and row["status"]=="INSUFFICIENT_EVIDENCE" for row in records)}


def policy_preview(api):
    project, known, candidate = api.project("Draft policy preview")
    api.write(project+"/test-cases", {"name":"Preview fixture","request":{"path":"/policy"},
                                     "schema":{"type":"object","required":["active"]}})
    capture = api.write(project+"/baselines", {"environmentId":known,"commitSha":"1"*40,"testbed":TESTBED},202)
    api.settle(capture["runId"],lambda claim: safe_payload(claim,{"active":True,"version":1}))
    api.approve(capture)
    replay = api.write("/runs", {"baselineRevisionId":capture["baselineId"],"candidateEnvironmentId":candidate,
                                 "commitSha":"2"*40,"testbed":TESTBED},202)
    api.settle(replay["runId"],lambda claim: safe_payload(claim,{"version":2}))
    case, = api.cases(replay["runId"])
    path = f"/results/{case['id']}"
    before = api.read(path)
    policy = before["comparisonPolicy"]
    preview = api.write(path+"/policy-preview",{"policy":policy | {"ignoredPaths":["/version","/active"]}},200)
    assert any(f["pointer"]=="/active" and f["severity"]=="BREAKING" for f in preview["findings"]), preview
    assert all(f["pointer"]!="/version" for f in preview["findings"]), preview
    api.write(path+"/policy-preview",{"policy":policy | {"comparedHeaders":["x-not-captured"]}},422)
    assert api.read(path) == before
    return {"required_field_still_breaking":True,"ignored_value_change_removed":True,
            "missing_headers_rejected":True,"original_result_unchanged":True}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("section", choices=["quality","latency","diagnosis","policy"])
    parser.add_argument("--stub-port", type=int)
    parser.add_argument("--provider-interval", type=float, default=0,
                        help="Minimum seconds between live diagnosis requests")
    args = parser.parse_args()
    if not 0 <= args.provider_interval <= 300:
        parser.error("--provider-interval must be between 0 and 300 seconds")
    api = Workspace()
    if args.section == "quality":
        print(json.dumps(quality(api),indent=2))
        return
    if args.section == "policy":
        print(json.dumps(policy_preview(api),indent=2))
        return
    def run(provider):
        if args.section == "diagnosis":
            return diagnosis_eval(api,provider,args.provider_interval)
        with tempfile.TemporaryDirectory() as directory:
            return latency(api,Path(directory),provider)
    if args.stub_port:
        with server(Stub,args.stub_port) as stub:
            result = run(stub)
    else:
        result = run(None)
    print(json.dumps(result,indent=2))


if __name__ == "__main__":
    main()
