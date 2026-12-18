# Invariant

Invariant is an API regression testing platform. It captures a sanitized known-good response, requires explicit approval, and replays pinned fixtures against a candidate API. PostgreSQL stores canonical state; a Java agent runs beside the target and connects to the control plane over outbound HTTPS.

[User manual](docs/user-manual.md) · [Lamp Shop demo](demo/README.md)

**Status: student MVP complete.** The [Lamp Shop walkthrough](demo/README.md) shows baseline capture and approval, a passing replay, an advisory warning, and a regression that blocks the CI gate. It runs locally with the Java agent. The Sydney beta was decommissioned on 18 December 2026 to eliminate idle infrastructure costs. Use the local walkthrough or request the current URL when the hosted demo is recreated. [MVP scope and verification](docs/implementation-status.md#student-mvp-closeout)

The [architecture overview](docs/system-guide.md#2-architecture-at-a-glance) shows how the hosted control plane coordinates customer-side agents. In local evaluation, the comparator classified 40 of 40 held-out synthetic cases correctly, and replaying 100 duplicate Kafka events left one logical result. The latest paced live Groq diagnosis evaluation matched 19 of 20 synthetic labeled cases (95%), with all returned evidence citations valid and both evidence-free cases correctly abstaining. [Evaluation methods and results](docs/release-evaluation.md)

## Start locally

Requirements: Java 21, Docker with Compose, Node.js `^20.19.0 || >=22.12.0`, OpenSSL. Python 3, curl, and jq are needed for smoke scripts.

```sh
./mvnw verify
npm --prefix frontend ci
npm --prefix frontend run build
docker compose up -d --wait
```

Start the backend in terminal 1. Keep the generated workspace key in this terminal; it is a local developer key, not a hosted customer login.

```sh
export INVARIANT_LOCAL_WORKSPACE_KEY="$(openssl rand -hex 24)"
java -jar backend/target/invariant-backend-0.1.0-SNAPSHOT.jar \
  --spring.profiles.active=local-workspace
```

In terminal 2:

```sh
curl --fail http://127.0.0.1:8080/actuator/health
npm --prefix frontend run dev
```

Open <http://127.0.0.1:5173> and use the key printed with `printf '%s\n' "$INVARIANT_LOCAL_WORKSPACE_KEY"` in terminal 1. PostgreSQL is `invariant/invariant_local` on `127.0.0.1:5432`; Flyway applies migrations at backend startup. The named `postgres_data` volume persists after `docker compose down`.

## Useful checks

```sh
./scripts/smoke-projects.sh
python3 scripts/smoke-fixtures.py
python3 scripts/smoke-fixture-import.py
python3 scripts/smoke-capture-review.py
python3 scripts/smoke-agent.py
```

The project smoke script is shell, so run `./scripts/smoke-projects.sh`. These scripts write records to the configured database; use a disposable local database for repeated checks. Use the [HTTPS setup below](#run-kafka-backed-execution-over-https) for the agent, hybrid, CI, and responsive browser checks.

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
python3 scripts/smoke-ci.py
```

The smoke test uses Kafka, PostgreSQL, TLS, and a temporary loopback HTTP target. It verifies capture and approval, a passing replay, a required-field regression, scoped lease recovery, retry exhaustion, and an uncertain mutation. It creates sample records in the configured database. Set `INVARIANT_DISPATCH_BOOTSTRAP` or `INVARIANT_REDIS_URL` if your Kafka or Redis listener uses a custom port. Redis defaults to `redis://127.0.0.1:6379`. PostgreSQL supplies progress and conservative claim limits when Redis is disabled or unavailable. [Agent enrollment and worker commands](docs/api/agent-contract.md#kafka-backed-worker)

To check the browser flow on a disposable database, start Vite in the same environment with the HTTPS proxy and local certificate:

```sh
NODE_EXTRA_CA_CERTS="$INVARIANT_TEST_CA" npm --prefix frontend run dev
```

In the terminal with the workspace key and Java trust store, run `npm --prefix frontend run smoke:browser`. Set `INVARIANT_BROWSER_EXECUTABLE` to the path to Brave or Chromium.

## Understand and operate the project

- [System guide](docs/system-guide.md): architecture, key files, agent/customer workflow, security boundaries, decisions, and next steps.
- [Implementation status](docs/implementation-status.md): verified behavior, partial work, and open release requirements.
- [PRD and AWS audit](docs/prd-project-audit.md): requirement-by-requirement findings, Sydney beta inventory, cost analysis, and code revision.
- [Hosted customer runbook](docs/hosted-customer-runbook.md): Cognito, workspaces, signed agent releases and cost controls.
- [Demo onboarding guide](demo/README.md): sample fixtures and a loopback mock service for local or hosted replay.
- [Part 5 AWS pilot guide](docs/part-5-deployment-guide.md): deployment, private operator access, recovery, cost boundaries, and teardown.
- [P1 runbook](docs/p1-runbook.md) and [release evaluation](docs/release-evaluation.md): configurable diagnosis, trends, measurements, and quality gaps.
- [REST contract](docs/api/rest-contract.md), [agent contract](docs/api/agent-contract.md), [fixture/policy formats](docs/formats/README.md), [database guide](docs/database/README.md).
- [PRD](docs/Invariant%20%E2%80%94%20Product%20Requirements%20Document%20%28MVP%29.md), [architecture design](docs/Invariant%20%E2%80%94%20Architecture%20Design%20Document%20%28ADD%20v1.0%29.md), and [implementation plan](docs/implementation-plan.md) are source design documents.

## Stop local services

Stop foreground backend and Vite processes with Ctrl-C. If you used the background HTTPS startup above, run `kill "$backend_pid"` in that terminal. Then run `docker compose --profile messaging down` if the messaging profile was started, otherwise `docker compose down`. This retains the named Postgres volume. To intentionally delete local data too, use `docker compose down --volumes`.
