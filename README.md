# Invariant

Invariant is an API regression testing platform. In the local workspace you can configure environments, version or import fixtures, capture a known-good response, explicitly approve it, replay the pinned suite, and inspect redacted field-level evidence. PostgreSQL is the system of record. Optional Kafka dispatch and HTTPS connect the control plane to the Java agent. [Current status and known limitations](docs/implementation-status.md)

- [Technical study guide](docs/study/README.md) for Parts 1–4.
- [AWS Free Plan and CI pilot guide](docs/part-5-deployment-guide.md) for Part 5.
- [Setup, environment variables and troubleshooting](docs/study/runbook.md) for a fresh clone.
- [Implemented architecture and execution flows](docs/study/architecture.md) and the [implementation sequence](docs/implementation-plan.md#implementation-sequence).

The commands below use Java 21 and the Maven Wrapper, an npm-supported Node version (`^20.19.0 || >=22.12.0`), Docker Compose, Bash and OpenSSL. Python 3, curl and jq run the smoke checks. Browser acceptance uses an installed Chromium-based browser. Compose runs infrastructure. Start the backend, Vite and Java agent separately on the host.

## Run the local workspace

Install JDK 21, Node.js 22.12+ with npm, Docker with Compose, and OpenSSL. From the repository root:

```sh
./mvnw verify
npm --prefix frontend ci
npm --prefix frontend run build
docker compose up -d --wait
```

Start the backend and keep this terminal for API smoke checks. Generate the workspace key once per backend startup.

```sh
export INVARIANT_LOCAL_WORKSPACE_KEY="$(openssl rand -hex 24)"
java -jar backend/target/invariant-backend-0.1.0-SNAPSHOT.jar \
  --spring.profiles.active=local-workspace > /tmp/invariant-local-backend.log 2>&1 &
backend_pid=$!
curl --fail --silent --show-error --retry 10 --retry-connrefused --retry-delay 1 \
  http://127.0.0.1:8080/actuator/health
```

Health should report `UP`. In a second terminal, run `npm --prefix frontend run dev` and open the [local app](http://127.0.0.1:5173). Enter the key generated in the first terminal. To see it again, run `printf '%s\n' "$INVARIANT_LOCAL_WORKSPACE_KEY"` in that terminal. If you lose the key, restart the backend with a new one. The running process uses the key it received at startup.

The `local-workspace` profile binds to loopback and requires a key of at least 24 characters. API clients can exchange it through `POST /api/v1/local-session` with a JSON `key` field. Keep the returned `invariant_session` cookie and send the returned token in `X-CSRF-Token` for writes. The Vite proxy keeps browser requests on the same origin.

Stop the backend with `kill "$backend_pid"` before rebuilding the JAR so the running JVM releases the old archive.

## Use the React workspace

Open **Projects** to set up a project and its environments, **Test cases** to author or import fixtures, and **Baselines** to capture and approve a reference. **Runs** shows queued, live and terminal runs with filters, case histories, JSON diffs and downloadable redacted JSON or JUnit reports. **Settings → Client agents** includes enrollment, environment bindings and revocation.

For agent enrollment and live capture from the browser, start the [HTTPS backend and Compose services](#run-kafka-backed-execution-over-https) first. In the terminal that runs Vite, trust the same development certificate and point the proxy at the HTTPS backend.

```sh
export INVARIANT_BACKEND_URL=https://localhost:8443
export NODE_EXTRA_CA_CERTS="$tls_dir/server.crt"
npm --prefix frontend run dev
```

Sign in with the workspace key from backend startup. Keep target credentials and URL mappings on the agent host. Hosted CI credentials, advisory diagnosis and measured-latency views are later milestones.

### Browser acceptance test

With the HTTPS backend, Kafka, and Vite running, launch the test against a disposable workspace database. It uses the packaged Java agent, a temporary loopback target, and an installed Chromium-based browser. It creates sample records and waits for the agent heartbeat window to verify the offline state.

```sh
export INVARIANT_BROWSER_EXECUTABLE="$(command -v brave)"
npm --prefix frontend run smoke:browser
```

Set `INVARIANT_BROWSER_EXECUTABLE` to the path of Chromium or Chrome if preferred. The defaults are Vite at `http://127.0.0.1:5173` and the backend at `https://localhost:8443`. The test prints the location of its desktop, tablet, and mobile screenshots.

## Try fixture import

Create a fresh project. Open **Import JSON → Load example → Preview import** to see **6 ready, 2 duplicate, and 2 invalid** rows. Preview creates zero fixtures. Choose **Import 6 fixtures** to save the ready rows and open the fixture list. Use **History** to read earlier revisions after editing or retiring a fixture. [Ten-row example](docs/formats/fixtures.import-example.json)

Run the smoke checks from the terminal that exported the workspace key. These commands create sample records in the configured database. The project script requires `curl` and `jq`. The fixture scripts use Python 3.

```sh
./scripts/smoke-projects.sh
python3 scripts/smoke-fixtures.py
python3 scripts/smoke-fixture-import.py
```

The import smoke check submits the same commit concurrently with the same idempotency key and verifies that the fixture count stays at six. It also verifies that a stale preview creates no partial import.

## Try the local agent

Build the agent and run its smoke test. It starts a temporary loopback HTTP target, creates a capture claim, and uses the sanitized observation to replay equivalent and changed responses. The test also checks credential echoes, request timeouts and response limits. It runs without the workspace backend or database.

```sh
./mvnw -pl agent -am verify
python3 scripts/smoke-agent.py
```

To run a claim against your own controlled test target, see the [local mapping and claim instructions](docs/api/agent-contract.md#local-functional-runner).

## Try capture review and approval

With PostgreSQL and the backend running in `local-workspace` mode, run this in the terminal that exported the workspace key.

```sh
python3 scripts/smoke-capture-review.py
```

The smoke check creates a sample project and temporary loopback target. It captures a draft, records all four review decisions, approves explicitly, and replays the pinned revision after editing and retiring the fixture. It also verifies that incomplete evidence blocks approval and that a missing required field blocks replay. Use a scratch database if you want to keep the sample records separate. [Capture and replay API](docs/api/rest-contract.md#capture-review-and-replay)

## Run Kafka-backed execution over HTTPS

Start the optional messaging services and build the JARs.

```sh
docker compose --profile messaging up -d --wait
./mvnw verify
```

For local testing, make a short-lived localhost certificate and a Java trust store. Use the deployment's normal certificate and trust chain outside local development.

```sh
tls_dir="$(mktemp -d)"
openssl req -x509 -newkey rsa:2048 -nodes -days 2 -subj /CN=localhost \
  -addext 'subjectAltName=DNS:localhost,IP:127.0.0.1' \
  -keyout "$tls_dir/server.key" -out "$tls_dir/server.crt"
openssl pkcs12 -export -inkey "$tls_dir/server.key" -in "$tls_dir/server.crt" \
  -out "$tls_dir/server.p12" -passout pass:local-test-ssl
keytool -importcert -noprompt -alias invariant-local -file "$tls_dir/server.crt" \
  -keystore "$tls_dir/trust.p12" -storepass local-test-ssl
export INVARIANT_LOCAL_WORKSPACE_KEY="$(openssl rand -hex 24)"
export INVARIANT_DISPATCH_ENABLED=true
export INVARIANT_EXECUTION_REDIS_ENABLED=true
export INVARIANT_PORT=8443
export INVARIANT_BACKEND_URL=https://localhost:8443
export INVARIANT_TEST_CA="$tls_dir/server.crt"
export JAVA_TOOL_OPTIONS="-Djavax.net.ssl.trustStore=$tls_dir/trust.p12 -Djavax.net.ssl.trustStorePassword=local-test-ssl"
SERVER_SSL_ENABLED=true SERVER_SSL_KEY_STORE="file:$tls_dir/server.p12" \
  SERVER_SSL_KEY_STORE_PASSWORD=local-test-ssl \
  java -jar backend/target/invariant-backend-0.1.0-SNAPSHOT.jar --spring.profiles.active=local-workspace \
  >"$tls_dir/backend.log" 2>&1 &
backend_pid=$!
curl --fail --silent --show-error --retry 15 --retry-connrefused --retry-delay 1 \
  --cacert "$INVARIANT_TEST_CA" "$INVARIANT_BACKEND_URL/actuator/health"
python3 scripts/smoke-hybrid.py
```

The smoke test uses Kafka, PostgreSQL, TLS, and a temporary loopback HTTP target. It verifies capture and approval, a passing replay, a required-field regression, scoped lease recovery, retry exhaustion, and an uncertain mutation. It creates sample records in the configured database. Set `INVARIANT_DISPATCH_BOOTSTRAP` or `INVARIANT_REDIS_URL` if your Kafka or Redis listener uses a custom port. Redis defaults to `redis://127.0.0.1:6379`. PostgreSQL supplies progress and conservative claim limits when Redis is disabled or unavailable. [Agent enrollment and worker commands](docs/api/agent-contract.md#kafka-backed-worker)

To repeat the Redis outage check with the smoke test, run this against a disposable Compose stack. The script waits for the `offline` marker after its first successful replay and verifies progress and claim throttling during the outage.

```sh
handoff="$(mktemp -d)"
INVARIANT_TEST_REDIS_HANDOFF="$handoff" python3 scripts/smoke-hybrid.py &
smoke_pid=$!
while [ ! -s "$handoff/ready" ] && kill -0 "$smoke_pid" 2>/dev/null; do sleep 1; done
if [ -s "$handoff/ready" ]; then
  docker compose --profile messaging stop redis
  touch "$handoff/offline"
fi
wait "$smoke_pid"
docker compose --profile messaging up -d --wait redis
```

## Local database and optional services

PostgreSQL 17 defaults to `127.0.0.1:5432`, database and user `invariant`, and local password `invariant_local`. Flyway applies [V1](backend/src/main/resources/db/migration/V1__initial_schema.sql) when the backend starts. Later migrations, including the [claim throttling table](backend/src/main/resources/db/migration/V2__agent_claim_windows.sql), are applied in order. Flyway records them in `public.flyway_schema_history`. [Schema and transaction guide](docs/database/README.md)

Copy `.env.example` to `.env` to override local values. Compose reads it automatically. Export the same values in the backend and frontend terminals before starting them:

```sh
set -a
. ./.env
set +a
```

If you change the backend port, set `INVARIANT_BACKEND_URL` to match. PostgreSQL uses the configured credentials when initializing an empty volume. The named `postgres_data` volume preserves the database across `docker compose down`.

```sh
docker compose --profile messaging up -d --wait
```

The optional `messaging` profile starts Kafka on host port `9092` and Redis on host port `6379` with health checks. Services within Compose use `kafka:29092` and `redis:6379`. Stop the stack with `docker compose --profile messaging down`.

## Repository layout

| Path | Purpose |
| --- | --- |
| `backend/` | Spring Boot API, PostgreSQL repositories, fixture validator, and Flyway migration. |
| `frontend/` | React and TypeScript workspace served by Vite. |
| `comparison/` | Shared fixture types, response schema validation, and deterministic comparison. |
| `agent/` | Standalone Java CLI for target execution and evidence redaction. Run `java -jar agent/target/invariant-agent-0.1.0-SNAPSHOT.jar --version` after building. |
| `docs/` | Product and architecture documents, [REST contract](docs/api/rest-contract.md), [OpenAPI](docs/api/openapi.json), [agent protocol](docs/api/agent-contract.md), and [fixture formats](docs/formats/README.md). |
| `design/` | Responsive design exports and the [UI/UX freeze](design/stitch_invariant_api_platform_ui/UI-UX-Freeze.md). |
