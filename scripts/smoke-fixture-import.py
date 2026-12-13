#!/usr/bin/env python3
"""Check fixture import preview and confirmation through a local-workspace API."""

import concurrent.futures
import http.cookiejar
import json
import os
from pathlib import Path
import urllib.error
import urllib.request
import uuid


def main():
    key = os.environ.get("INVARIANT_LOCAL_WORKSPACE_KEY")
    if not key:
        raise SystemExit("Set INVARIANT_LOCAL_WORKSPACE_KEY to the backend's local workspace key.")
    base = os.environ.get("INVARIANT_BACKEND_URL", "http://127.0.0.1:8080") + "/api/v1"
    cookies = http.cookiejar.CookieJar()
    client = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(cookies))

    def call(method, path, expected, body=None, headers=None, opener=client):
        headers = dict(headers or {})
        if body is not None:
            headers["Content-Type"] = "application/json"
            body = json.dumps(body).encode()
        try:
            response = opener.open(urllib.request.Request(base + path, body, headers, method=method), timeout=10)
        except urllib.error.HTTPError as error:
            response = error
        with response:
            result = json.load(response)
            assert response.status == expected, (method, path, response.status, result)
            return result

    login = call("POST", "/local-session", 200, {"key": key})
    csrf = {"X-CSRF-Token": login["csrfToken"]}
    create = lambda name: call("POST", "/projects", 201, {"name": name}, csrf)
    project = create("Import smoke")
    other = create("Import scope check")
    fixtures = f"/projects/{project['id']}/test-cases"
    example = Path(__file__).resolve().parents[1] / "docs/formats/fixtures.import-example.json"
    sample = json.loads(example.read_text())
    preview = call("POST", fixtures + "/imports/preview", 200, sample, csrf)
    assert [preview[field] for field in ("parsed", "ready", "duplicate", "invalid")] == [10, 6, 2, 2]
    assert [row["disposition"] for row in preview["rows"]] == ["READY"] * 6 + ["DUPLICATE"] * 2 + ["INVALID"] * 2
    assert preview["rows"][8]["issues"][0]["path"] == "/request/path"
    assert preview["rows"][9]["issues"][0]["path"] == "/policy/ignoredPaths/0"
    assert not call("GET", fixtures, 200)["items"]

    route = f"/imports/{preview['previewId']}/commit"
    commit = csrf | {"Idempotency-Key": uuid.uuid4().hex}
    wrong_scope = call("POST", f"/projects/{other['id']}/test-cases" + route, 404, headers=commit)
    assert wrong_scope["code"] == "RESOURCE_NOT_FOUND"
    cookie = next(cookie for cookie in cookies if cookie.name == "invariant_session")

    def retry(_):
        return call("POST", fixtures + route, 201, headers=commit | {"Cookie": f"{cookie.name}={cookie.value}"},
                    opener=urllib.request.build_opener())

    with concurrent.futures.ThreadPoolExecutor(2) as pool:
        first, second = pool.map(retry, range(2))
    assert first == second and len(first["fixtureIds"]) == 6
    assert [first[field] for field in ("imported", "skippedDuplicate", "skippedInvalid")] == [6, 2, 2]
    result = call("GET", fixtures, 200)["items"]
    assert {item["id"] for item in result} == set(first["fixtureIds"])
    assert all(item["currentRevision"]["version"] == 1 for item in result)
    other_key = csrf | {"Idempotency-Key": uuid.uuid4().hex}
    assert call("POST", fixtures + route, 409, headers=other_key)["code"] == "IMPORT_PREVIEW_STALE"

    ready = {"fixtures": [{"name": "No partial insert", "request": {"path": "/one"}},
                          {"name": "Name race", "request": {"path": "/two"}}]}
    stale = call("POST", fixtures + "/imports/preview", 200, ready, csrf)
    call("POST", fixtures, 201, ready["fixtures"][1], csrf | {"Idempotency-Key": uuid.uuid4().hex})
    assert call("POST", fixtures + f"/imports/{stale['previewId']}/commit", 409,
                headers=other_key)["code"] == "IMPORT_PREVIEW_STALE"
    names = {item["currentRevision"]["name"] for item in call("GET", fixtures, 200)["items"]}
    assert len(names) == 7 and "No partial insert" not in names
    print("Import smoke passed: 6 ready, 2 duplicates, 2 invalid. Preview created nothing, retries converged, and stale commit inserted nothing.")


if __name__ == "__main__":
    main()
