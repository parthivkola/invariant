#!/usr/bin/env python3
"""Exercise fixture validation and lifecycle via an Invariant local-workspace backend."""

import concurrent.futures
import http.cookiejar
import json
import os
import urllib.error
import urllib.parse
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
        request = urllib.request.Request(base + path, body, headers, method=method)
        try:
            response = opener.open(request, timeout=10)
        except urllib.error.HTTPError as error:
            response = error
        except (TimeoutError, urllib.error.URLError) as error:
            raise SystemExit(
                f"{method} {path} could not get a response from {base}. "
                "Check /actuator/health and the backend log. If you rebuilt while it was running, "
                "restart the backend with the current JAR and the same local workspace key."
            ) from error
        with response:
            data = response.read()
            data = json.loads(data) if data else None
            assert response.status in (expected if isinstance(expected, tuple) else (expected,)), (
                method, path, expected, response.status, data
            )
            if response.status >= 400:
                assert data["correlationId"] == response.headers["X-Correlation-Id"]
            return data, response.headers, response.status

    login, _, _ = call("POST", "/local-session", 200, {"key": key})
    csrf = {"X-CSRF-Token": login["csrfToken"]}
    project, project_headers, _ = call("POST", "/projects", 201, {"name": "Fixture smoke"}, csrf)
    collection = f"/projects/{project['id']}/test-cases"
    token = uuid.uuid4().hex
    create = csrf | {"Idempotency-Key": token}
    write = {
        "name": " Health ",
        "request": {"path": "/health", "query": [{"name": "tag", "value": "a"}, {"name": "tag", "value": "b"}]},
        "schema": {
            "type": "object",
            "minProperties": 1,
            "$defs": {"status": {"type": "boolean"}},
            "properties": {"ok": {"$ref": "#/$defs/status"}},
        },
    }

    for request in ({"path": "https://example.com/health"}, {"path": "/a/%2e%2e/health"}, {"path": "/health?x=y"}):
        invalid = write | {"request": request}
        validation, _, _ = call("POST", collection + "/validate", 200, invalid, csrf)
        error, _, _ = call("POST", collection, 422, invalid, create)
        assert validation["normalized"] is None
        assert error["details"] == validation["issues"]
        assert validation["issues"][0]["path"] == "/request/path"

    bad_pointer = write | {"policy": {"ignoredPaths": ["/bad~2pointer"]}}
    validation, _, _ = call("POST", collection + "/validate", 200, bad_pointer, csrf)
    error, _, _ = call("POST", collection, 422, bad_pointer, create)
    assert error["details"] == validation["issues"]
    assert error["details"][0]["code"] == "INVALID_JSON_POINTER"
    long_pointer = write | {"policy": {"ignoredPaths": ["/item" * 1000 + "~"]}}
    call("POST", collection, 422, long_pointer, create)
    for schema in ({"type": "wrong"}, {"$ref": "https://example.invalid/schema"}, {"$ref": "#"}):
        call("POST", collection, 422, write | {"schema": schema}, create)
    validation, _, _ = call("POST", collection + "/validate", 200, write, csrf)
    normalized = validation["normalized"]
    assert normalized is not None, validation
    assert normalized["request"]["method"] == "GET" and normalized["mandatory"] is True

    first, first_headers, _ = call("POST", collection, 201, write, create)
    route = "/test-cases/" + first["id"]
    initial_revision = first["currentRevision"]
    assert initial_revision["version"] == 1 and initial_revision["name"] == "Health"
    assert initial_revision["request"]["query"] == write["request"]["query"]
    assert "body" not in initial_revision["request"]
    assert call("POST", collection, 201, normalized, create)[0] == first
    assert call("POST", collection, 409, write | {"name": "Changed"}, create)[0]["code"] == "IDEMPOTENCY_CONFLICT"
    assert call("POST", collection, 409, write | {"name": "HEALTH"},
                csrf | {"Idempotency-Key": uuid.uuid4().hex})[0]["code"] == "FIXTURE_NAME_CONFLICT"

    later = write | {"request": {"path": "/ready"}}
    old_tag = first_headers["ETag"]
    edit = csrf | {"Idempotency-Key": uuid.uuid4().hex, "If-Match": old_tag}
    call("POST", route + "/revisions", 428, later, csrf | {"Idempotency-Key": uuid.uuid4().hex})
    updated, updated_headers, _ = call("POST", route + "/revisions", 201, later, edit)
    assert updated["currentRevision"]["version"] == 2
    assert updated["currentRevision"]["comparisonPolicyRevisionId"] != initial_revision["comparisonPolicyRevisionId"]
    assert updated_headers["ETag"] != old_tag
    assert call("POST", route + "/revisions", 201, later, edit)[0] == updated
    stale = edit | {"Idempotency-Key": uuid.uuid4().hex}
    assert call("POST", route + "/revisions", 412, later, stale)[0]["code"] == "STALE_RESOURCE"

    # Concurrent submissions with the same key must converge on the same committed revision.
    same_key = csrf | {"Idempotency-Key": uuid.uuid4().hex, "If-Match": updated_headers["ETag"]}
    cookie = next(cookie for cookie in cookies if cookie.name == "invariant_session")
    def repeat(_):
        return call("POST", route + "/revisions", 201, later, same_key | {"Cookie": f"{cookie.name}={cookie.value}"},
                    opener=urllib.request.build_opener())
    with concurrent.futures.ThreadPoolExecutor(2) as pool:
        submitted = list(pool.map(repeat, range(2)))
    assert submitted[0][0] == submitted[1][0]
    assert submitted[0][0]["currentRevision"]["version"] == 3
    revisions, _, _ = call("GET", route + "/revisions?limit=1", 200)
    next_cursor = revisions["nextCursor"]
    assert next_cursor and revisions["items"][0]["version"] == 3
    older, _, _ = call("GET", route + "/revisions?cursor=" + urllib.parse.quote(next_cursor), 200)
    assert [row["version"] for row in older["items"]] == [2, 1]
    old_route = route + "/revisions/" + initial_revision["id"]
    assert call("GET", old_route, 200)[0] == initial_revision
    listing, _, _ = call("GET", collection + "?q=/ready&method=GET&validation=VALID&status=ACTIVE", 200)
    assert [row["id"] for row in listing["items"]] == [first["id"]]
    call("POST", route + "/retire", 204, headers=csrf | {"If-Match": submitted[0][1]["ETag"]})
    retired, retired_headers, _ = call("GET", route, 200)
    assert retired["status"] == "RETIRED"
    assert not call("GET", collection + "?status=ACTIVE", 200)[0]["items"]
    assert call("GET", collection + "?status=RETIRED", 200)[0]["items"][0]["id"] == first["id"]
    assert call("GET", old_route, 200)[0] == initial_revision
    assert call("POST", route + "/revisions", 201, later, edit)[0] == updated
    call("POST", route + "/revisions", 409, later,
         csrf | {"Idempotency-Key": uuid.uuid4().hex, "If-Match": retired_headers["ETag"]})

    mutation = {"name": "Mutation sample", "request": {"path": "/orders", "method": "POST", "body": None}}
    call("POST", collection, 422, mutation, csrf | {"Idempotency-Key": uuid.uuid4().hex})
    call("PATCH", f"/projects/{project['id']}", 200, {"settings": {"mutationsEnabled": True}},
         csrf | {"If-Match": project_headers["ETag"]})
    mutation_key = csrf | {"Idempotency-Key": uuid.uuid4().hex}
    saved, _, _ = call("POST", collection, 201, mutation, mutation_key)
    assert saved["currentRevision"]["request"]["body"] is None
    # The project ETag also covers the fixture count returned in its representation.
    _, new_project_headers, _ = call("GET", f"/projects/{project['id']}", 200)
    call("PATCH", f"/projects/{project['id']}", 200, {"settings": {"mutationsEnabled": False}},
         csrf | {"If-Match": new_project_headers["ETag"]})
    assert call("POST", collection, 201, mutation, mutation_key)[0] == saved
    invalid_now, _, _ = call("GET", collection + "?validation=INVALID", 200)
    assert [row["id"] for row in invalid_now["items"]] == [saved["id"]]
    call("GET", f"/test-cases/{saved['id']}/revisions/{initial_revision['id']}", 404)
    print(f"Fixture smoke passed. Project {project['id']}, retired fixture {first['id']}.")


if __name__ == "__main__":
    main()
