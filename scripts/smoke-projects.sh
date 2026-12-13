#!/usr/bin/env bash
set -euo pipefail

if [[ -z "${INVARIANT_LOCAL_WORKSPACE_KEY:-}" && -t 0 ]]; then
  # A separate terminal can run the test without putting the key in shell history.
  read -rsp 'Local workspace key used to start the backend: ' INVARIANT_LOCAL_WORKSPACE_KEY || true
  printf '\n' >&2
fi
if [[ -z "${INVARIANT_LOCAL_WORKSPACE_KEY:-}" ]]; then
  printf '%s\n' 'Set INVARIANT_LOCAL_WORKSPACE_KEY to the key used by the backend, or follow the local workspace startup commands in README.md.' >&2
  exit 1
fi
base="${INVARIANT_BACKEND_URL:-http://127.0.0.1:8080}/api/v1"
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT

call() {
  local expected=$1 method=$2 path=$3 status
  shift 3
  status=$(curl -sS -b "$tmp/cookies" -c "$tmp/cookies" -D "$tmp/headers" -o "$tmp/body" \
    -w '%{http_code}' -X "$method" "$base$path" "$@")
  if [[ $status != "$expected" ]]; then
    printf 'Expected %s from %s %s, received %s\n' "$expected" "$method" "$path" "$status" >&2
    cat "$tmp/body" >&2
    exit 1
  fi
}
etag() {
  awk 'tolower($1) == "etag:" {sub(/\r$/, "", $2); print $2}' "$tmp/headers"
}

call 401 GET /projects
# Pass the key through stdin rather than placing it in a curl argument.
printf '%s' "$INVARIANT_LOCAL_WORKSPACE_KEY" | jq -Rs '{key: .}' |
  call 200 POST /local-session -H 'Content-Type: application/json' --data-binary @-
csrf=$(jq -er .csrfToken "$tmp/body")
write=(-H 'Content-Type: application/json' -H "X-CSRF-Token: $csrf")

call 403 POST /projects -H 'Content-Type: application/json' --data '{"name":"No CSRF"}'
call 201 POST /projects "${write[@]}" --data '{"name":"API smoke"}'
project=$(jq -er .id "$tmp/body")
project_route="/projects/$project"
call 200 GET "$project_route"
project_tag=$(etag)
call 428 PATCH "$project_route" "${write[@]}" --data '{"description":"Missing ETag"}'
call 200 PATCH "$project_route" "${write[@]}" -H "If-Match: $project_tag" --data '{"description":"Updated"}'
jq -e '.description == "Updated"' "$tmp/body" >/dev/null
call 200 GET '/projects?limit=1'
jq -e '.items | length == 1' "$tmp/body" >/dev/null

call 201 POST "$project_route/environments" "${write[@]}" \
  --data '{"alias":"candidate","role":"CANDIDATE","allowedHosts":["localhost"],"baseUrl":"http://localhost:8081"}'
environment=$(jq -er '.id | select(. != "")' "$tmp/body")
jq -e '.version == 1' "$tmp/body" >/dev/null
call 200 GET "$project_route/environments"
jq -e --arg id "$environment" '.items | length == 1 and .[0].id == $id' "$tmp/body" >/dev/null
environment_route="/environments/$environment"
call 200 GET "$environment_route"
first_tag=$(etag)
call 200 PATCH "$environment_route" "${write[@]}" -H "If-Match: $first_tag" --data '{"baseUrl":null}'
jq -e '.version == 2 and .baseUrl == null and .alias == "candidate"' "$tmp/body" >/dev/null
second_tag=$(etag)
call 412 PATCH "$environment_route" "${write[@]}" -H "If-Match: $first_tag" --data '{"alias":"Stale"}'
jq -e '.code == "STALE_RESOURCE" and (.correlationId | length > 0)' "$tmp/body" >/dev/null
call 204 DELETE "$environment_route" -H "X-CSRF-Token: $csrf" -H "If-Match: $second_tag"
call 200 GET "$environment_route"
jq -e '.version == 2 and .retiredAt != null' "$tmp/body" >/dev/null

printf 'Project and environment smoke passed. Project %s, retired environment %s\n' "$project" "$environment"
