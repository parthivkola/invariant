# 10. Fresh-clone setup and execution

Use a development workspace for learning, and a fresh disposable workspace for smoke tests. The repository's local profiles and credentials are development configuration. The [Part 5 guide](../part-5-deployment-guide.md) covers the EC2 pilot and scoped GitHub gate.

## Install and inspect

From a terminal, install packages with your operating system's package manager. On Arch Linux, the prerequisites map to `git`, `jdk21-openjdk`, `nodejs`, `npm`, `docker`, `docker-compose`, `python`, `curl`, `jq` and `openssl`. The JDK includes `keytool`. Install a local Chromium-based browser before browser acceptance. Verify Docker daemon access in your current session. Install the matching JDK and Docker Desktop or Compose equivalents on other platforms. The shell examples use Bash.

```sh
git clone <repository-url>
cd invariant
java -version
node --version
npm --version
docker compose version
docker info
python3 --version
./mvnw -version
```

Replace `<repository-url>` with your repository's clone address before running the command. `git clone` downloads history and creates the checkout. Version commands should report Java 21, a Node version matching `^20.19.0 || >=22.12.0`, and Maven 3.9.11 through the wrapper. Docker must show a reachable engine. Set the shell's `JAVA_HOME` or `PATH` if the compiler runs with the wrong version. On the first wrapper run, download failures may indicate offline Maven Central access or a missing archive utility. Use `mvnw.cmd` from a compatible Windows environment and adapt the Bash scripts using WSL or an equivalent shell.

## Build and start the direct local profile

Run from the repository root.

```sh
./mvnw verify
npm --prefix frontend ci
npm --prefix frontend run build
docker compose up -d --wait
export INVARIANT_LOCAL_WORKSPACE_KEY="$(openssl rand -hex 24)"
java -jar backend/target/invariant-backend-0.1.0-SNAPSHOT.jar \
  --spring.profiles.active=local-workspace > /tmp/invariant-local-backend.log 2>&1 &
backend_pid=$!
curl --fail --silent --show-error --retry 15 --retry-connrefused --retry-delay 1 \
  http://127.0.0.1:8080/actuator/health
npm --prefix frontend run dev
```

| Command | Expected effect | Where to start debugging |
| --- | --- | --- |
| Maven `verify` | Resolves the reactor and builds the comparison JAR, a Spring Boot executable backend JAR and a shaded agent JAR. Look for `BUILD SUCCESS`. | `./mvnw -version` for Java 21; `./mvnw -B clean verify` if stale classes are suspected. |
| npm `ci` | Installs the lockfile's versions into `frontend/node_modules`. | Match Node's engine requirement. Lockfile mismatch calls for deliberate dependency reconciliation. |
| Frontend `build` | `tsc --noEmit` checks types, then Vite writes hashed assets and the HTML entry under `frontend/dist`. | Read the first TypeScript diagnostic before investigating bundling. |
| Compose `up` | Creates a local network, the named volume and a healthy PostgreSQL container. | `docker compose ps` and `docker compose logs postgres`. A bound host port conflicts with another listener. |
| Key and backend startup | Generates a 48-character hex key, exports it to child processes, enables local sign-in and logs startup. The backend validates/applies migrations. | Keep the same key for sign-in and all API scripts. Check the first Flyway, datasource or bind error in the backend log. |
| Health `curl` | Waits for the local server and prints JSON with `"status":"UP"`. | Check the real backend URL and process log. Kafka is optional and health does not verify dispatcher readiness. |
| Vite `dev` | Starts on loopback, normally `http://127.0.0.1:5173`, with backend API proxy and hot module updates. | Check the terminal for strict-port error or upstream TLS/connect error. Open the URL Vite prints. |

Open Vite and enter the key generated in the backend terminal. To use another shell for tests, load the **same** key through your local environment. Generating a second value does not change the key in the running backend. Use the same browser host throughout to preserve the cookie. `npm --prefix frontend run preview` serves the built bundle using the preview proxy.

Use `curl -i` for headers and a shell cookie jar for a manual read. Run in the terminal that exported the key. Keep the temporary file private.

```sh
origin=${INVARIANT_BACKEND_URL:-http://127.0.0.1:8080}
cookies=$(mktemp)
session=$(printf '%s' "$INVARIANT_LOCAL_WORKSPACE_KEY" | jq -Rs '{key:.}' |
  curl -fsS -c "$cookies" -H 'Content-Type: application/json' --data-binary @- "$origin/api/v1/local-session")
csrf=$(printf '%s' "$session" | jq -r '.csrfToken')
curl -fsS -b "$cookies" "$origin/api/v1/projects?limit=10"
printf '%s' '{"name":"Study workspace"}' |
  curl -fsS -b "$cookies" -H "X-CSRF-Token: $csrf" -H 'Content-Type: application/json' \
    --data-binary @- "$origin/api/v1/projects"
rm -f "$cookies"
unset session csrf
```

The first POST sets the local HTTP session cookie and returns the request token. GET returns a page of projects. The second POST creates one project with defaults. Set `CURL_CA_BUNDLE` to the certificate for these commands when using HTTPS, or add `--cacert` to each curl invocation. For a complete write/edit example use `scripts/smoke-projects.sh`. On 412, GET the object again and decide whether to reapply the edit. On ambiguous idempotent-write failure, retry the same canonical request with its original key.

## Start HTTPS for real agent dispatch

Follow the [exact certificate, trust store and startup commands](../../README.md#run-kafka-backed-execution-over-https). Stop the HTTP backend before changing profiles or ports.

1. `docker compose --profile messaging up -d --wait` starts the optional data services and checks their health. The single-node Kafka broker advertises a loopback host listener and an internal Compose listener. The JVM on the host uses the former.
2. `openssl req` creates a short-lived local server certificate for localhost. `openssl pkcs12` packages key and certificate for Spring Boot. `keytool -importcert` gives the Java client a trust store. Browser acceptance uses Vite's proxy, so the Vite Node process must trust the certificate with `NODE_EXTRA_CA_CERTS`.
3. Start the backend from the README with `INVARIANT_DISPATCH_ENABLED=true`. Ensure health reports UP with `curl --cacert "$INVARIANT_TEST_CA"`. Update Vite's `INVARIANT_BACKEND_URL` to the matching HTTPS localhost URL and launch Vite from a shell with the CA variable. Only one backend should own the selected port.
4. Create a project, a known-good environment and a candidate. In each environment, allow the controlled target host and declare only secret reference names needed by fixtures. Create a mandatory GET fixture and optional explicit response schema. Use the [example formats](../formats/README.md).
5. Start your controlled target on an operator-selected loopback port. In the agent's mapping JSON, set `targets` keyed by environment UUID, a `baseUrl`, `allowPrivate:true` for loopback and a `testbed` object with safe version strings. Supply any fixture header environment value locally. Use [the mapping example](../api/agent-contract.md#local-functional-runner).
6. Use Settings → Client agents to obtain enrollment for one or both environments. Run `java -jar agent/target/invariant-agent-0.1.0-SNAPSHOT.jar enroll "$INVARIANT_BACKEND_URL"` with `INVARIANT_ENROLLMENT_CREDENTIAL` set for that process. It returns the agent credential once. Pass it privately through `INVARIANT_AGENT_CREDENTIAL` to `work` or `poll`. Use a distinct writable result journal per worker scope on a filesystem that supports POSIX permissions. For example, run `java -jar agent/target/invariant-agent-0.1.0-SNAPSHOT.jar work "$INVARIANT_BACKEND_URL" "$environment_id" local-targets.json pending-result.json`. Start the known-good worker for capture and the candidate worker for replay. Use the optional run ID for run-scoped processing.
7. Capture using testbed values matching the mapping. Open and explicitly approve the completed capture. Replay it against the candidate with comparable evidence. For an exact field example use the [architecture walkthrough](architecture.md#from-editing-a-fixture-to-an-approved-baseline). For a setup that creates its own mock target, execute the hybrid or browser smoke.

The standalone command `java -jar agent/target/invariant-agent-0.1.0-SNAPSHOT.jar execute claim.json local-targets.json` prints an attempt result and needs neither a broker nor a database. The comparison JAR is a library loaded by the Java applications. It has no CLI entry point.

## Environment variables and configuration ownership

Copy `.env.example` to `.env` for local settings. Compose reads it automatically. To share its values with a JVM or Vite shell, export the trusted file's assignments using `set -a; . ./.env; set +a` in Bash. Set secrets separately. `--spring.profiles.active=local-workspace` selects the local login bean and cookie settings.

| Variable or property | Consumer and default | Meaning |
| --- | --- | --- |
| `INVARIANT_DB_PORT`, `INVARIANT_DB_NAME`, `INVARIANT_DB_USER`, `INVARIANT_DB_PASSWORD` | Compose and Spring. `5432`, `invariant`, `invariant`, `invariant_local`. | Host loopback datasource and database initialization. Changing database init values does not recreate roles/databases on an existing volume. |
| `INVARIANT_PORT`, `INVARIANT_BACKEND_URL` | Spring port `8080`; Vite/direct scripts default HTTP `127.0.0.1:8080`; hybrid and browser backend use HTTPS `localhost:8443`. | Match port and scheme. Vite routes both API and health to its upstream. |
| `INVARIANT_LOCAL_WORKSPACE_KEY` | Spring local profile and API/browser tests. Required for local sign-in, at least 24 characters. | A development member key. Keep it out of Git and logs. |
| `INVARIANT_DISPATCH_ENABLED`, `INVARIANT_DISPATCH_BOOTSTRAP`, `INVARIANT_DISPATCH_TOPIC`, `INVARIANT_DISPATCH_GROUP`, `INVARIANT_DISPATCH_REPLICAS` | Conditional Spring components. Off, `127.0.0.1:9092`, `invariant.tasks.v1`, `invariant-dispatch-v1`, one replica. | Kafka dispatch and agent routes. Use a distinct topic/group for an independent database. `INVARIANT_KAFKA_PORT` sets Compose's published listener separately. |
| `INVARIANT_EXECUTION_REDIS_ENABLED`, `INVARIANT_REDIS_URL`, `INVARIANT_REDIS_PORT` | Spring cache/throttle off by default, Redis URL `redis://127.0.0.1:6379`; Compose publishes 6379 by default. | With Redis enabled, the runtime can cache terminal progress and enforce the higher poll quota. |
| `SERVER_SSL_ENABLED`, `SERVER_SSL_KEY_STORE`, `SERVER_SSL_KEY_STORE_PASSWORD` | Spring HTTPS config, disabled by default locally. | Set via the local HTTPS commands and use a matching trusted certificate. |
| `INVARIANT_ENROLLMENT_CREDENTIAL`, `INVARIANT_AGENT_CREDENTIAL` | Java CLI `enroll`, then `work` or `poll`. | One-use enrollment secret and separate persistent or run-scoped bearer. |
| `JAVA_TOOL_OPTIONS`, `NODE_EXTRA_CA_CERTS`, `INVARIANT_TEST_CA` | JVM trust store, Vite Node process, hybrid Python TLS client/curl examples. | These trust stores are independent. Import or pass the matching localhost certificate. |
| `INVARIANT_BROWSER_EXECUTABLE`, `INVARIANT_BROWSER_URL`, `INVARIANT_BROWSER_BUILD_ROOT`, `INVARIANT_BROWSER_ARTIFACTS` | Browser check. Defaults `/usr/bin/brave`, `http://127.0.0.1:5173`, repo root, temporary directory. | Override browser, Vite URL, build output location and screenshot destination. |
| `INVARIANT_TEST_DISPATCH_MARKER`, `INVARIANT_TEST_REDIS_HANDOFF` | Optional hybrid scripts. | The marker file signals submission before Kafka starts. The handoff directory signals when to stop Redis using its `ready` and `offline` files. |
| `COMPOSE_PROJECT_NAME` | Docker Compose. Default derived from directory. | Pick a distinct name and set distinct host ports for an isolated stack. Use a second fresh database for browser acceptance. |

## API route map

All entries except health have prefix `/api/v1`. Browser endpoints require the local member session. Agent traffic also requires HTTPS, the correct protocol header and its own scoped bearer credential.

| Family | Implemented methods and endpoints |
| --- | --- |
| Bootstrap | `GET /actuator/health`; `POST /local-session` in local profile. |
| Configuration | `GET/POST /projects`; `GET/PATCH /projects/{id}`; `GET/POST /projects/{id}/environments`; `GET/PATCH/DELETE /environments/{id}`. Environment DELETE retires. |
| Fixtures | `GET/POST /projects/{id}/test-cases`; `POST …/test-cases/validate`; `GET /test-cases/{id}`; `GET/POST …/{id}/revisions`; `GET …/{id}/revisions/{revision}`; `POST …/{id}/retire`. |
| Import | `POST /projects/{id}/test-cases/imports/preview`; `POST …/imports/{previewId}/commit`. |
| Baselines | `GET/POST /projects/{id}/baselines`; `GET /baselines/{id}`; `GET …/{id}/results`; `GET …/{id}/results/{result}`; `GET …/{id}/fixtures/{fixture}/result`; `POST …/{id}/approve` and `…/{id}/retire`. |
| Runs and reports | `GET/POST /runs`; `GET /projects/{id}/overview`; `GET /runs/{id}`; `GET …/{id}/results`; `GET /results/{id}`; `GET /runs/{id}/report?format=json` or `junit`. |
| Reviews | `GET/POST /baselines/{id}/reviews` and `/results/{id}/reviews`. |
| Agent management | `GET /projects/{id}/agents` and `GET /agents/{id}`; with dispatch, `POST /projects/{id}/agent-enrollments`, `POST /runs/{id}/agent-enrollments`, `DELETE /agent-enrollments/{id}`, `GET/PUT /agents/{id}/environments`, `POST /agents/{id}/revoke`. |
| CI credentials | Member-only `GET/POST /projects/{id}/ci-tokens` and `POST /ci-tokens/{id}/revoke`. Scoped bearer clients use HTTPS for permitted run and agent operations. |
| Worker | With dispatch, `POST /agents/enroll`, `POST /agents/heartbeat`, `POST /agents/tasks/claim`, `POST /agents/tasks/{id}/heartbeat` and `…/{id}/result`. |
| Direct harness | With local profile and dispatch off, `POST /local-execution/runs/{id}/claim` and `POST …/{id}/tasks/{taskId}/result`. |

Pagination uses server-issued cursors tied to resource/filter/session scope. Preserve filters when using a next-page cursor and reset the cursor when the query changes. See the [REST contract](../api/rest-contract.md) for supported filters and error envelopes.

# 11. Testing and debugging

Use disposable workspaces. Start a fresh database for browser acceptance. The API test scripts intentionally retain sample data until you tear down the isolated volume.

| Test and command | Setup, assertions and diagnostic scope |
| --- | --- |
| Build and format checks · `./mvnw -B clean verify`, `npm --prefix frontend ci`, `npm --prefix frontend run build`, `python3 -m json.tool docs/api/openapi.json >/dev/null`, `docker compose --profile messaging config --quiet` | Compile/package Java and check TypeScript and production bundle. JSON parse checks syntax. Compose resolves the model. Maven reports no JUnit tests. These checks do not assert runtime contract conformance. |
| Database/smoke baseline · `docker compose exec -T postgres psql -X -U invariant -d invariant -c 'TABLE public.flyway_schema_history;'` | With the default DB credentials, verifies Flyway versions. Start twice and compare history and project rows. To check DDL separately, create a scratch database with `createdb`, then run `psql -X -v ON_ERROR_STOP=1 -d invariant_scratch -f docs/database/schema.sql` from root using an authorized local connection. |
| Project API integration · `bash scripts/smoke-projects.sh` | Bash, curl, jq, real local API and PostgreSQL. Signs in using supplied key, creates configuration, expects stale edit 412, and retires the candidate. A separate SQL check in the audit verified both immutable environment revisions remained in storage. |
| Fixture API integration · `python3 scripts/smoke-fixtures.py` | Python standard library, cookie jar and real local API. Asserts matching error details for validation/write, path and pointer issues, normalized headers and ordered queries, new and old revisions, stale tag, duplicate-name and key conflict, concurrency, retirement and explicit JSON null. |
| Import API integration · `python3 scripts/smoke-fixture-import.py` | Reads the committed ten-row JSON; expects six ready, two duplicate and two invalid at known paths. Ensures zero fixtures after preview, cross-project preview unavailable, concurrent same-key confirmation yields same IDs, stale confirmation yields no partial fixture. Separate SQL-assisted audit cases exercised expiry and owner mismatch in disposable rows. |
| Agent component/system check · `python3 scripts/smoke-agent.py` | Python loopback HTTP server and packaged JAR. Drives real target HTTP with controlled configuration, checks redacted pointers and headers, exact deterministic findings, malformed/unsupported/empty/truncated bodies, timeout, query encoding, no redirect, local credentials and mutation guard. No backend required. |
| Functional integration · `python3 scripts/smoke-capture-review.py` | Local direct mode and packaged agent, temporary HTTP target. Covers competing approval, idempotent approval/verdict-preserving reviews, all dispositions, original fixture/policy after retirement, required field at `/active` and mandatory ERROR or INCONCLUSIVE. |
| Hybrid system · `python3 scripts/smoke-hybrid.py` | Real HTTPS and broker, PostgreSQL, optional Redis, loopback target and packaged agent. Checks protected route/protocol, scope/bindings, grant/renew, exact retry, receipt conflict, safe retries, disconnected replacement and uncertain mutation. Use the [Redis handoff commands](../../README.md#run-kafka-backed-execution-over-https) for the outage. A late-broker run uses `INVARIANT_TEST_DISPATCH_MARKER` before starting Kafka. Duplicate broker delivery counts were verified separately in the audit. |
| Browser end to end · `npm --prefix frontend run smoke:browser` | Fresh local DB, HTTPS backend, Vite, Kafka, installed browser and packaged agent. Creates records, uses a temporary target, opens the `/active` finding, downloads redacted reports, verifies state and focus. Delay, offline and injected 503 checks use Playwright controls; the agent's offline state uses actual heartbeat expiry. Checks at 1440/834/390 px and saves screenshots. |

Assertions exercise executable runtime paths and expected responses. They are smoke tests with representative cases. They provide no blanket coverage for clock boundaries, everything in the prototype, all policy combinations, production performance, or production security. Use [the recorded results and gaps](../implementation-status.md#verification-record) when reporting assurance.

## Triage and shutdown

| Symptom | Inspect and resolve |
| --- | --- |
| `INVARIANT_LOCAL_WORKSPACE_KEY` unset, 401 or script login timeout | Check health, process and backend log first. Reuse the same exported key and restart backend with the profile if the key was lost. Some scripts wait for the existing socket but are speaking to the wrong upstream. |
| 403 on a browser write | Send the cookie and corresponding `X-CSRF-Token` from the same host/session. A workspace bearer is not a local session. |
| 409 or 412 | Read the safe code and correlation ID. 412 means stale ETag. 409 can mean a changed idempotent request, a stale preview, invalid approval state or lost lease. Re-read the resource; keep the original key and data for an exact retry. |
| Kafka healthy but run still queued | Check dispatch flag, advertised host listener, topic and group. Query outbox due/published rows and task `dispatch_ready_at`. Inspect environment binding, agent scope/heartbeat and lease slots before retrying. |
| Agent cannot connect over HTTPS | Compare control-plane scheme/host/port, certificate name and Java trust store. Vite uses a separate Node trust configuration. Check token scope/version and that the profile includes agent routes. |
| Target times out or agent says mapping/credential missing | Inspect local mapping ID, allowed host and private-target setting. Verify references in the worker's environment, selected method/path and actual service logs using the correlation ID. Keep sensitive inputs out of diagnostics. |
| Vite health works but browser test detaches at “New project” | Tests expect a fresh workspace with zero projects at login. A populated database changes the default landing view. Start an isolated fresh database and use the same HTTPS and Vite settings. |
| Port busy or Flyway validation fails | Check `docker compose ps` and listeners. Choose matching alternate host and backend ports. Inspect `public.flyway_schema_history` and checksum errors before any repair. Restore committed migration content. |
| Low evidence or wrong verdict expectation | Inspect run result, body state, testbed metadata, policy revision and evidence flags. An established blocking finding wins over incomplete evidence. An expired ordinary observation is hidden at read time. |

Stop Vite and the foreground worker with Ctrl+C. For a background backend launched as above, run `kill "$backend_pid"` and inspect `tail -n 60 /tmp/invariant-local-backend.log`. Use `docker compose --profile messaging logs --tail 80` for broker, database and Redis output. `docker compose --profile messaging down` removes the local containers/network and leaves the named PostgreSQL volume. Use `down -v` only for the identified disposable stack when you intend to erase its test data. Remove any temporary TLS files and local mapping/journal files according to the workspace's needs.
