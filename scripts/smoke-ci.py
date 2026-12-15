#!/usr/bin/env python3
"""Integration check for scoped CI credentials and the PASS-only gate over real HTTPS."""

import datetime
import http.cookiejar
import json
import os
from pathlib import Path
import ssl
import subprocess
import tempfile
import threading
import time
import urllib.error
import urllib.request
import uuid

from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer


class Reference(BaseHTTPRequestHandler):
    def do_GET(self):
        assert self.headers.get("Authorization") == "Bearer local-reference"
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.end_headers()
        self.wfile.write(b'{"active":true}')

    def log_message(self, *_):
        pass


def main():
    origin = os.environ["INVARIANT_BACKEND_URL"]
    operator = os.environ.get("INVARIANT_OPERATOR_URL", origin)
    context = ssl.create_default_context(cafile=os.environ.get("INVARIANT_TEST_CA"))
    cookies = urllib.request.HTTPCookieProcessor(http.cookiejar.CookieJar())
    member = urllib.request.build_opener(cookies, urllib.request.HTTPSHandler(context=context))
    machine = urllib.request.build_opener(urllib.request.HTTPSHandler(context=context))
    csrf = {}

    def call(path, status, body=None, *, key=None, headers=None, token=None, method=None):
        selected = dict(csrf if token is None else {"Authorization": "Bearer " + token})
        if body is not None:
            selected["Content-Type"] = "application/json"
        if key:
            selected["Idempotency-Key"] = key
        selected.update(headers or {})
        request = urllib.request.Request((operator if token is None else origin) + "/api/v1" + path, headers=selected,
                                         data=None if body is None else json.dumps(body).encode(), method=method)
        try:
            response = (member if token is None else machine).open(request, timeout=10)
        except urllib.error.HTTPError as failure:
            response = failure
        with response:
            assert response.status == status, (path,response.status,status,response.read())
            result = json.load(response) if response.headers.get_content_type() == "application/json" else None
            return result, response.headers

    csrf["X-CSRF-Token"] = call("/local-session",200,{"key":os.environ["INVARIANT_LOCAL_WORKSPACE_KEY"]})[0]["csrfToken"]
    project = call("/projects",201,{"name":"CI acceptance"})[0]["id"]
    prefix = f"/projects/{project}"
    reference = call(prefix+"/environments",201,{"alias":"Reference","role":"KNOWN_GOOD",
                     "allowedHosts":["127.0.0.1"],"secretRefs":["INVARIANT_DEMO_AUTH"]})[0]["id"]
    candidate = call(prefix+"/environments",201,{"alias":"Candidate","role":"CANDIDATE",
                     "allowedHosts":["127.0.0.1"],"secretRefs":["INVARIANT_DEMO_AUTH"]})[0]["id"]
    call(prefix+"/test-cases",201,{"name":"Health contract","request":{"method":"GET","path":"/health",
         "headers":{"authorization":{"secretRef":"INVARIANT_DEMO_AUTH"}}},
         "schema":{"type":"object","required":["active"],"properties":{"active":{"type":"boolean"}}}},key=uuid.uuid4().hex)
    conditions = {"seedVersion":"gate-1","dependencyVersion":"demo-1","settingsVersion":"demo-1","concurrency":1}
    capture = call(prefix+"/baselines",202,{"environmentId":reference,"commitSha":"a"*40,
                   "testbed":conditions},key=uuid.uuid4().hex)[0]
    issuance = call(prefix+"/agent-enrollments",201,{"name":"Reference agent","environmentIds":[reference]})[0]
    java = ["java","-jar","agent/target/invariant-agent-0.1.0-SNAPSHOT.jar"]
    with tempfile.TemporaryDirectory() as folder, ThreadingHTTPServer(("127.0.0.1",0),Reference) as target:
        threading.Thread(target=target.serve_forever,daemon=True).start()
        target_map = Path(folder)/"reference.json"
        target_map.write_text(json.dumps({"targets":{reference:{"baseUrl":f"http://127.0.0.1:{target.server_port}",
                              "allowPrivate":True,"testbed":conditions}}}))
        agent = json.loads(subprocess.check_output(java+["enroll",origin],timeout=15,
                          env=os.environ | {"INVARIANT_ENROLLMENT_CREDENTIAL":issuance["enrollmentCredential"]}))
        for _ in range(10):
            subprocess.run(java+["poll",origin,reference,str(target_map),folder+"/receipt.json"],check=True,
                           timeout=18,stdout=subprocess.DEVNULL,env=os.environ |
                           {"INVARIANT_AGENT_CREDENTIAL":agent["agentCredential"],
                            "INVARIANT_DEMO_AUTH":"Bearer local-reference"})
            if call("/runs/"+capture["runId"],200)[0]["status"] == "COMPLETED":
                break
            time.sleep(.5)
        target.shutdown()
        baseline = "/baselines/"+capture["baselineId"]
        _, headers = call(baseline,200)
        call(baseline+"/approve",200,{"name":"Pinned CI baseline","rationale":"Verify seeded demo","confirmed":True},
             key=uuid.uuid4().hex,headers={"If-Match":headers["ETag"]})

        def issue(project_path, scopes, **extra):
            expires = datetime.datetime.now(datetime.timezone.utc)+datetime.timedelta(hours=1)
            return call(project_path+"/ci-tokens",201,
                        {"name":"Gate","scopes":scopes,"expiresAt":expires.isoformat(),**extra})[0]

        all_scopes = ["runs:submit","runs:read","agents:bootstrap"]
        read_only = issue(prefix,["runs:read"])
        token = issue(prefix,all_scopes)
        secret = token["credential"]
        captured = "/runs/"+capture["runId"]
        call(captured,404,token=secret)
        protected = 403 if operator == origin else 404
        call("/projects",protected,token=secret)
        call(baseline+"/approve",protected,{},token=secret)
        data = {"baselineRevisionId":capture["baselineId"],"candidateEnvironmentId":candidate,
                "commitSha":"b"*40,"testbed":conditions}
        call("/runs",403,data,token=read_only["credential"],key=uuid.uuid4().hex)
        key = uuid.uuid4().hex
        queued = call("/runs",202,data,token=secret,key=key)[0]
        replacement = issue(prefix,all_scopes,replacesTokenId=token["token"]["id"])
        rotated = replacement["credential"]
        assert call("/runs",202,data,token=rotated,key=key)[0] == queued
        call("/ci-tokens/"+token["token"]["id"]+"/revoke",204,method="POST")
        call("/runs/"+queued["runId"],401,token=secret)
        call("/runs/"+queued["runId"],200,token=rotated)
        call("/runs/"+queued["runId"],404,token=read_only["credential"])
        other = call("/projects",201,{"name":"Other CI workspace"})[0]["id"]
        other_token = issue("/projects/"+other,all_scopes)["credential"]
        call("/runs",404,data,token=other_token,key=uuid.uuid4().hex)
        call("/runs/"+queued["runId"]+"/agent-enrollments",404,{"name":"Wrong project"},token=other_token)
        page = call(prefix+"/ci-tokens?limit=1",200)[0]
        assert len(page["items"]) == 1 and page["nextCursor"]
        assert all("credential" not in token for token in page["items"])
        print("CI scope, ownership, token listing, rotation and revocation passed.",flush=True)

        for variant, expected, verdict in [("clean",0,"PASS"),("breaking",1,"FAIL")]:
            reports = Path(folder)/variant
            result = subprocess.run(["python3","scripts/ci-replay.py"],timeout=90,env=os.environ | {
                "INVARIANT_CI_TOKEN":rotated,"INVARIANT_BASELINE_ID":capture["baselineId"],
                "INVARIANT_CANDIDATE_ID":candidate,"INVARIANT_REPORT_DIR":str(reports),
                "INVARIANT_DEMO_VARIANT":variant})
            assert result.returncode == expected
            assert json.loads((reports/"report.json").read_text())["run"]["verdict"] == verdict
            assert (reports/"report.xml").is_file()
            if variant == "breaking":
                assert '"/active"' in (reports/"report.json").read_text()
        print("PASS-only CI gate, exact /active failure and redacted reports passed.",flush=True)


if __name__ == "__main__":
    main()
