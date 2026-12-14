# Invariant

Invariant is an API regression testing platform. The local workspace supports project and environment setup, fixture authoring, immutable revision history, retirement, and two-step JSON import. The local agent can execute functional capture and replay claims and emit sanitized evidence. [Implementation plan](docs/implementation-plan.md)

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

## Local database and optional services

PostgreSQL 17 defaults to `127.0.0.1:5432`, database and user `invariant`, and local password `invariant_local`. Flyway applies [V1](backend/src/main/resources/db/migration/V1__initial_schema.sql) when the backend starts. It records the migration in `public.flyway_schema_history`. [Schema and transaction guide](docs/database/README.md)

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
