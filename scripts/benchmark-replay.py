#!/usr/bin/env python3
"""Measure disposable Kafka-backed replays using real HTTPS agents and a 100-ms loopback target."""
import argparse
import http.cookiejar
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import math
import os
from pathlib import Path
import ssl
import subprocess
import tempfile
import threading
import time
from urllib import error, request
import uuid

ROOT = Path(__file__).resolve().parents[1]
AGENT = ROOT / "agent/target/invariant-agent-0.1.0-SNAPSHOT.jar"


class BenchmarkTarget(ThreadingHTTPServer):
    request_queue_size = 32


class Target(BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def do_GET(self):
        with self.server.count_lock:
            self.server.active += 1
            self.server.peak = max(self.server.peak,self.server.active)
        try:
            time.sleep(0.100)
            body = b'{"ok":true}'
            self.send_response(200)
            self.send_header("Content-Type","application/json")
            self.send_header("Content-Length",str(len(body)))
            self.end_headers()
            self.wfile.write(body)
        finally:
            with self.server.count_lock:
                self.server.active -= 1


class Api:
    def __init__(self):
        self.origin = os.environ["INVARIANT_BACKEND_URL"]
        if not self.origin.startswith(("https://localhost:","https://127.0.0.1:")):
            raise SystemExit("Use a disposable loopback HTTPS backend.")
        context = ssl.create_default_context(cafile=os.environ["INVARIANT_TEST_CA"])
        self.client = request.build_opener(request.HTTPSHandler(context=context),
                                           request.HTTPCookieProcessor(http.cookiejar.CookieJar()))
        self.headers = {}
        login = self.call("/local-session",200,{"key":os.environ["INVARIANT_LOCAL_WORKSPACE_KEY"]})
        self.headers["X-CSRF-Token"] = login["csrfToken"]

    def call(self, route, expected, payload=None, *, method=None, extra=None, include_headers=False):
        headers = self.headers | (extra or {})
        if payload is not None:
            headers["Content-Type"] = "application/json"
        if payload is not None or method == "POST":
            headers["Idempotency-Key"] = uuid.uuid4().hex
        data = None if payload is None else json.dumps(payload).encode()
        try:
            response = self.client.open(request.Request(self.origin+"/api/v1"+route,data,headers,
                                        method=method or ("POST" if data else "GET")),timeout=15)
        except error.HTTPError as failure:
            response = failure
        with response:
            raw = response.read()
            if response.status != expected:
                raise AssertionError((route,response.status,raw.decode()))
            value = json.loads(raw) if raw else None
            return (value,response.headers) if include_headers else value

    def wait(self, identifier, workers):
        until = time.monotonic()+850
        while time.monotonic() < until:
            for worker in workers:
                if worker.poll() is not None:
                    raise RuntimeError("A Java benchmark worker exited early")
            try:
                run = self.call("/runs/"+identifier,200)
            except (TimeoutError, error.URLError):
                # A status read can time out under load while execution remains recoverable.
                time.sleep(1)
                continue
            if run.get("completedAt"):
                return run
            time.sleep(0.30)
        raise TimeoutError(identifier)


def java_env():
    return os.environ | {"JAVA_TOOL_OPTIONS":os.environ.get("JAVA_TOOL_OPTIONS","") + " -Xms32m -Xmx96m"}


def launch_workers(api, project, environment, target, bed, directory, width):
    mapping = directory/"mapping.json"
    mapping.write_text(json.dumps({"targets":{environment:{"baseUrl":f"http://127.0.0.1:{target.server_port}",
                                     "allowPrivate":True,"testbed":bed}}}))
    enrolled = []
    for index in range(width):
        issue = api.call(project+"/agent-enrollments",201,
                         {"name":f"Benchmark agent {index+1}","environmentIds":[environment]})
        enrollment = subprocess.run(["java","-jar",str(AGENT),"enroll",api.origin],check=True,capture_output=True,
                                    env=java_env() | {"INVARIANT_ENROLLMENT_CREDENTIAL":issue["enrollmentCredential"]},
                                    timeout=12)
        enrolled.append(json.loads(enrollment.stdout)["agentCredential"])
    return [subprocess.Popen(["java","-jar",str(AGENT),"work",api.origin,environment,str(mapping),
                             str(directory/f"journal-{index}.json")],
                            env=java_env() | {"INVARIANT_AGENT_CREDENTIAL":credential},
                            stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL) for index,credential in enumerate(enrolled)]


def stop(workers):
    for worker in workers:
        if worker.poll() is None:
            worker.terminate()
    for worker in workers:
        try:
            worker.wait(timeout=5)
        except subprocess.TimeoutExpired:
            worker.kill()
            worker.wait()


def p95(values):
    return round(sorted(values)[math.ceil(0.95*len(values))-1],2)


def metrics(run, target):
    identifier = uuid.UUID(run["id"])
    # The attempt span starts on lease and ends on receipt, so it includes agent preparation and local TLS traffic.
    query = f"""
        SELECT tr.elapsed_ms,
            extract(epoch FROM (a.started_at-t.created_at))*1000 AS queue_ms,
            greatest(0,extract(epoch FROM (a.completed_at-a.started_at))*1000-tr.elapsed_ms) AS overhead_ms
        FROM invariant.task_results tr JOIN invariant.execution_tasks t
          ON (t.project_id,t.id)=(tr.project_id,tr.task_id)
        JOIN invariant.execution_attempts a ON (a.project_id,a.task_id,a.attempt_number)
          =(tr.project_id,tr.task_id,tr.attempt_number) WHERE tr.run_id='{identifier}';
    """
    cmd = ["docker","exec",os.environ["INVARIANT_BENCH_DB_CONTAINER"],"psql","-XAt","-v","ON_ERROR_STOP=1",
           "-U",os.environ.get("INVARIANT_DB_USER","invariant"),"-d",os.environ["INVARIANT_DB_NAME"],"-c",query]
    rows = subprocess.check_output(cmd,text=True).splitlines()
    values = [tuple(map(float,row.split("|"))) for row in rows]
    from datetime import datetime
    seconds = (datetime.fromisoformat(run["completedAt"])-datetime.fromisoformat(run["createdAt"])).total_seconds()
    total = run["progress"]["tasks"]["total"]
    if not values:
        return {"id":str(identifier),"verdict":run["verdict"],"requests":total,"observations":0,"seconds":seconds}
    http, queue, overhead = map(list,zip(*values))
    return {"id":str(identifier),"verdict":run["verdict"],"requests":total,"observations":len(values),
            "seconds":round(seconds,3),"requests_per_second":round(len(values)/seconds,2),
            "http_p50_ms":round(sorted(http)[len(http)//2],2),"http_p95_ms":p95(http),"queue_p95_ms":p95(queue),
            "lease_overhead_p95_ms":p95(overhead),"peak_target_concurrency":target.peak,
            "task_errors":run["progress"]["tasks"]["terminalError"]}


def benchmark(api, target, sizes, widths, repeats):
    for size in sizes:
        project = "/projects/"+api.call("/projects",201,{"name":f"Benchmark {size}","settings":{"concurrency":10}})["id"]
        known = api.call(project+"/environments",201,
                         {"alias":"Known","role":"KNOWN_GOOD","allowedHosts":["127.0.0.1"],"concurrency":10})["id"]
        candidate = api.call(project+"/environments",201,
                             {"alias":"Candidate","role":"CANDIDATE","allowedHosts":["127.0.0.1"],"concurrency":10})["id"]
        for index in range(size):
            api.call(project+"/test-cases",201,{"name":f"Request {index + 1}","request":{"path":f"/bench/{index+1}"}})
        for width in widths:
            _, settings_headers = api.call(project,200,include_headers=True)
            api.call(project,200,{"settings":{"concurrency":width}},method="PATCH",
                     extra={"If-Match":settings_headers["ETag"]})
            bed = {"seedVersion":"benchmark-1","dependencyVersion":"mock-100ms","settingsVersion":"loopback-1","concurrency":width}
            with tempfile.TemporaryDirectory() as temporary:
                workers = launch_workers(api,project,known,target,bed,Path(temporary),width)
                try:
                    capture = api.call(project+"/baselines",202,{"environmentId":known,"commitSha":"1"*40,"testbed":bed})
                    capture_run = api.wait(capture["runId"],workers)
                    assert capture_run["status"] == "COMPLETED", capture_run
                finally:
                    stop(workers)
            baseline = "/baselines/"+capture["baselineId"]
            _, headers = api.call(baseline,200,include_headers=True)
            api.call(baseline+"/approve",200,{"name":f"Benchmark width {width}","rationale":"Matched seeded target",
                                             "confirmed":True},extra={"If-Match":headers["ETag"]})
            with tempfile.TemporaryDirectory() as temporary:
                workers = launch_workers(api,project,candidate,target,bed,Path(temporary),width)
                try:
                    for repeat in range(repeats+1):
                        target.peak = 0
                        replay = api.call("/runs",202,{"baselineRevisionId":capture["baselineId"],
                            "candidateEnvironmentId":candidate,"commitSha":"2"*40,"testbed":bed})
                        run = api.wait(replay["runId"],workers)
                        print(json.dumps(metrics(run,target) | {"concurrency":width,"repeat":repeat,
                                                                "warmup":repeat==0}),flush=True)
                finally:
                    stop(workers)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--sizes",nargs="+",type=int,default=[100,500])
    parser.add_argument("--widths",nargs="+",type=int,default=[10,5,1])
    parser.add_argument("--repeats",type=int,default=3)
    args = parser.parse_args()
    with BenchmarkTarget(("127.0.0.1",0),Target) as target:
        target.count_lock = threading.Lock()
        target.active = 0
        target.peak = 0
        thread = threading.Thread(target=target.serve_forever,daemon=True)
        thread.start()
        try:
            benchmark(Api(),target,args.sizes,args.widths,args.repeats)
        finally:
            target.shutdown()
            thread.join()


if __name__ == "__main__":
    main()
