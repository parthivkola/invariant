# Invariant: System Guide

This guide explains the current code and the shortest path through it. It describes the repository as it exists, including unfinished product work.

## 1. What Invariant is

Invariant checks whether a candidate HTTP service still behaves like an approved known-good service. A fixture describes one request and the policy describes what matters in its response. The agent sends that request to a client-controlled target, removes sensitive data locally, and returns a bounded observation. The shared comparison library evaluates the response. A replay is PASS, FAIL, or INCONCLUSIVE; an LLM diagnosis is advisory and cannot change that verdict.

**Deployment model:** the target is one Invariant-hosted control plane supporting customer agents on workstations or CI. The replacement [Sydney beta](https://16.178.232.197) runs with Cognito and private PostgreSQL and Kafka. Public signup is enabled. Browser sign-in, workspace isolation and the Lamp Shop demo passed against the live service. See the [hosted runbook](hosted-customer-runbook.md) and [demo guide](../demo/README.md).

## 2. Architecture at a glance

```mermaid
flowchart LR
  Browser[Operator browser] -->|session API| Backend[Spring Boot control plane]
  CI[GitHub Actions] -->|scoped CI token| Backend
  Backend --> DB[(PostgreSQL: canonical data)]
  Backend --> Outbox[Transactional outbox]
  Outbox --> Kafka[Kafka: task notification]
  Agent[Customer-side Java agent] -->|outbound HTTPS: enroll, heartbeat, claim, result| Backend
  Agent -->|bounded HTTP using local mappings/secrets| Target[Known-good or candidate target]
  Backend --> Compare[Shared comparison code]
  Compare --> DB
  Backend -. optional, sanitized evidence .-> LLM[Configured OpenAI-compatible provider]
  Browser --> Frontend[React + TypeScript]
  Frontend -->|same-origin API requests| Backend
```

PostgreSQL owns projects, immutable fixture/environment revisions, approved baselines, tasks, leases, results, evidence, tokens, and provider settings. Kafka wakes workers; it is not the source of truth. Redis can accelerate progress and throttling, but PostgreSQL is the fallback. The agent initiates all network connections, so a client target need not be reachable from AWS and needs no inbound port opened for Invariant.

## 3. How a customer workflow should work

The sequence below describes the hosted profile. Local checks use a test identity provider. Production sign-in needs a configured Cognito user pool and public HTTPS endpoint.

1. **Open the hosted site and register or sign in.** The target v1.4 site has separate branded **Create account** and **Sign in** actions. A new user verifies email through Cognito. The Cognito template defaults to invitation-only mode. The Sydney beta opts in to public signup. Local development's shared key is not a customer login.
2. **Create or join a workspace.** A verified first-time user with no membership creates a workspace and becomes its owner. Invitation acceptance is optional, shown for an invitation link or through a secondary “Have an invitation?” action. In the current checkout the browser sends the workspace displayed in each tab. The backend rechecks membership and resource ownership on every request. Clients without the workspace header use the session selection.
3. **Add fixtures and policy.** Browser CRUD and JSON import preview/confirmation are implemented. Preview does not save fixtures; confirmation saves the ready rows. Revisions are immutable and retirement does not erase history.
4. **Capture and review a baseline.** Capture records sanitized known-good observations. A reviewer selects a documented disposition and explicitly approves a complete capture. Approval pins fixture and policy revisions; later edits do not rewrite that snapshot.
5. **Install the agent beside the target.** The current distributable is built locally as `agent/target/invariant-agent-0.1.0-SNAPSHOT.jar`; the release workflow published an attested agent JAR at version 0.1.0. The host needs Java 21, outbound HTTPS to the control plane, local reachability to the approved target, and access only to the required local secret references and a writable private result-journal directory. Run it as an unprivileged OS user; allow outbound HTTPS to Invariant and only the approved target hosts/ports. It needs no inbound firewall rule, PostgreSQL/Kafka/Redis access, AWS credentials, or machine-admin permission.
6. **Enroll the agent.** A workspace operator issues a short-lived, one-use enrollment secret bound to a project and explicit environments (or to one run for CI). The agent exchanges it over HTTPS. The server stores credential digests and returns the long-lived agent credential only once. The operator can revoke the agent. Do not paste keys into source control, fixtures, or logs.
7. **Configure local targets and secrets.** A local mapping binds environment IDs to base URLs, testbed version labels, and safety settings. Fixture secret references resolve from the agent process environment or local secret source. The mapping and actual secret values remain on the customer machine; never send them to the control plane.
8. **Run a capture or replay.** The backend pins approved revisions and creates work. The agent heartbeats and claims work over outbound HTTPS, checks host/scheme/IP and execution limits, performs the request, redacts before upload, and submits an idempotent result with a lease fence. The UI shows progress, deterministic verdicts, field-level evidence, and reports.
9. **Review and improve.** A failing replay never silently replaces its approved baseline. Diagnosis may summarize only bounded sanitized evidence. Project LLM settings accept an OpenAI-compatible endpoint, model, label, and write-only key encrypted by the backend; unsupported native provider protocols need a provider adapter.

### Credentials are different things

| Credential | Used by | Scope and storage |
| --- | --- | --- |
| Local workspace key | Developer browser login | One trusted local workspace; shared key configured when backend starts. Not suitable for customers. |
| CI token | GitHub Actions | Specific scopes such as run submission/read and agent bootstrap; store as a GitHub secret. |
| Enrollment secret | New agent | Short-lived, one-use; exchange for an agent credential. |
| Agent credential | Installed agent | Project/environment or run scoped; supplied only to the agent process, revocable. |
| Target secret | Agent to target | Resolved on the client machine; never stored in fixtures or cloud evidence. |
| LLM provider key | Backend to provider | Project setting, write-only API, encrypted at rest with a deployment encryption key. |
| AWS operator access | Project maintainer | SSM and AWS login; does not grant a customer application login. |

## 4. Key repository files

| Path | Responsibility and connection |
| --- | --- |
| `pom.xml`, `mvnw` | Java 21 Maven reactor and checked-in wrapper. Builds comparison first, then backend and agent. |
| `comparison/src/main/java/com/invariant/comparison/` | Shared fixture, policy, pointer and deterministic comparison types; imported by backend and agent. |
| `backend/src/main/java/com/invariant/InvariantApplication.java` | Starts Spring Boot and loads feature packages. |
| `backend/src/main/java/com/invariant/project/`, `environment/`, `fixture/` | REST controllers and services for workspace configuration, validation and revision management. |
| `backend/src/main/java/com/invariant/execution/` | Capture/review/replay, agent protocol, CI, dispatch, reports, evidence, latency, diagnosis and provider configuration. |
| `backend/src/main/java/com/invariant/security/` | Local-only browser session and route security. The hosted profile adds Cognito-compatible sign-in, workspace membership and per-request access checks. |
| `backend/src/main/resources/db/migration/V*__*.sql` | Ordered Flyway schema changes. A migration runs once per database and is recorded in `flyway_schema_history`. |
| `backend/src/main/resources/application*.yml` | Spring defaults and local workspace profile. Secrets/host allowlists belong in environment configuration, not committed values. |
| `agent/src/main/java/com/invariant/agent/AgentMain.java` | CLI entry point (`--help`, `--version`, `enroll`, `work`, `poll`, and local execute). |
| `agent/src/main/java/com/invariant/agent/LocalExecutor.java`, `ResponseRedactor.java` | Bounded target HTTP, local credential resolution, and sanitization before upload. |
| `frontend/src/App.tsx`, `api.ts`, feature panels | React navigation, same-origin API client and project, fixture, baseline, agent, run and settings screens. |
| `compose.yaml` | PostgreSQL 17 by default; Kafka and Redis via the `messaging` profile. Named volume persists local DB data. |
| `docs/api/`, `docs/contracts/`, `docs/formats/`, `docs/database/` | Wire contracts, state/redaction rules, fixture/policy formats and schema notes. |
| `scripts/`, `.github/workflows/` | Smoke, browser, evaluation and CI gate automation. These scripts create data; use a disposable database for destructive or repeatable checks. |

## 5. Important design choices

- **JDBC and SQL instead of JPA:** the application uses explicit SQL through Spring `JdbcClient`. This makes row locks, `INSERT … RETURNING`, conditional state transitions, transaction boundaries and PostgreSQL-specific lease fencing visible. The trade-off is more handwritten mapping and SQL; there is no ORM-managed object graph.
- **Immutable revisions:** editing a fixture/environment creates a new revision. Approved baselines store revision IDs and sanitized observations, so later edits or retirement do not change past decisions.
- **Transactional outbox:** a task and its notification intent commit together in PostgreSQL. A publisher may deliver a Kafka notification more than once; task identity and result receipts make duplicate delivery/retries converge on one logical outcome.
- **Leases and fencing:** each attempt gets a monotonically increasing fence. A late agent with an old fence cannot overwrite the current outcome. A timed-out HTTP mutation may already have reached the target, so uncertain mutations terminate rather than being retried automatically.
- **Redact at the edge:** agent secrets and raw response bodies stay local. The server validates sanitized evidence and recomputes deterministic comparison. Diagnosis gets a smaller allowlisted evidence representation.
- **Advisory AI:** model output is explanatory only; it cannot turn a deterministic FAIL or INCONCLUSIVE into PASS. Provider configuration is currently OpenAI-compatible, endpoint-host allowlisted, and encrypted with a deployment key.

## 6. Current alignment and remaining scope

The [PRD v1.4](Invariant%20%E2%80%94%20Product%20Requirements%20Document%20%28MVP%29.md) requires shared hosting, public self-registration, branded onboarding, workspace isolation and a guided first-project demo. The checkout implements hosted OIDC session and workspace ownership foundations, and the former Sydney beta exercised public signup before its 18 December retirement. The detailed [architecture diagrams](Invariant%20%E2%80%94%20Architecture%20Design%20Document%20%28ADD%20v1.0%29.md) still show legacy topology; use the [hosted runbook](hosted-customer-runbook.md) for recovery/redeployment and the [demo guide](../demo/README.md) for the intended sample workflow.

| Area | Current state |
| --- | --- |
| P0 project/environment/fixture/import/revisions/review/replay/comparison | Implemented; local database and smoke/browser checks have recorded passing results. See [status](implementation-status.md). |
| Agent, leases, outbox, Kafka, CI, reports | The local suite covers recovery, stale results and both CI verdicts. Live HTTPS and replay have evidence on the replacement Sydney beta. Both the original pilot and replacement Sydney beta recorded GitHub-hosted clean, breaking and unavailable-worker outcomes. |
| P1 repeated latency, trends, diagnosis and BYOK settings | Implemented and evaluated locally. A fresh PostgreSQL database applied V1–V7. The adapter supports OpenAI-compatible Chat Completions. v1.4 supports the OpenAI-compatible adapter with Groq qualification. The 500-case matrix completed, and the paced live Groq run met the diagnosis target (19/20). Processing-overhead p95 remains inconsistent. |
| Optional P2 traffic-based fixture generation, external OpenAPI import, broad provider adapters | Planned/absent. Do not confuse JSON fixture import with traffic-based generation. |
| Customer SaaS identity and tenancy | The local provider smoke exercises PKCE, two workspace owners, tab scoping, invitations and revocation. Live Cognito sign-in, two independent real-inbox accounts, password reset, invitation acceptance/revocation and the expanded tenant matrix passed. Public abuse controls and sole-owner recovery remain deferred. |
| Agent distribution, retention and operations | The first attested agent release and workspace member controls are available. The hosted profile purges ordinary expired run evidence and import previews. Fresh-user artifact verification, pinned-baseline retention, hosted gate, health alarms and isolated recovery passed before retirement. Full public recovery cutover remains deferred. |

Optional PRD features need separate checks: LLM diagnosis and trends are P1 and present; automatic fixture generation from traffic and provider-specific native API adapters are not. The initial live diagnosis run scored 55%; the subsequent paced Groq run scored 95% on the same 20 labeled synthetic cases and met the local PRD diagnosis metrics. See the [release evaluation](release-evaluation.md#advisory-diagnosis) for conditions and limitations.

## 7. Run and verify locally

Prerequisites: Java 21, Docker Compose, Node.js `^20.19.0 || >=22.12.0`, Python 3, curl, jq, and a Chromium-based browser for browser checks. From the repository root:

```sh
./mvnw verify
npm --prefix frontend ci
npm --prefix frontend run build
docker compose up -d --wait
export INVARIANT_LOCAL_WORKSPACE_KEY="$(openssl rand -hex 24)"
java -jar backend/target/invariant-backend-0.1.0-SNAPSHOT.jar --spring.profiles.active=local-workspace
```

In another terminal, run `npm --prefix frontend run dev`, open `http://127.0.0.1:5173`, and paste the workspace key. Health: `curl --fail http://127.0.0.1:8080/actuator/health`. For endpoint workflows use `scripts/smoke-projects.sh`, `scripts/smoke-fixtures.py`, `scripts/smoke-fixture-import.py`, `scripts/smoke-capture-review.py`, and `scripts/smoke-agent.py`. Kafka/Redis integration uses `docker compose --profile messaging up -d --wait` and `scripts/smoke-hybrid.py`; consult the root [README](../README.md) for complete setup commands. No Java unit-test suite or Vitest suite currently exists; `mvn verify` is a build/package check, not proof every workflow is tested.

Stop local services with Ctrl-C for foreground processes and `docker compose --profile messaging down` (or `docker compose down` without the optional profile). The named database volume remains until explicitly removed; do not delete it if you need local data.

### Configuration that matters

`.env.example` documents local Compose settings. Compose reads `.env`; Spring reads exported variables when the backend starts; Vite reads `INVARIANT_BACKEND_URL` when the frontend server starts.

| Variable | Purpose |
| --- | --- |
| `INVARIANT_LOCAL_WORKSPACE_KEY` | Local-only browser sign-in key, set before backend startup. Use a long random value; the same shell/process must retain it. This is not customer authentication. |
| `INVARIANT_DB_NAME`, `INVARIANT_DB_USER`, `INVARIANT_DB_PASSWORD`, `INVARIANT_DB_PORT` | PostgreSQL connection used by Compose and backend. The example credentials are for local development only. |
| `INVARIANT_BACKEND_URL` | Vite proxy destination, default `http://127.0.0.1:8080`; use the HTTPS origin for local agent/dispatch flows. |
| `INVARIANT_DISPATCH_ENABLED`, `INVARIANT_DISPATCH_BOOTSTRAP` | Turn on Kafka-backed dispatch and name its broker. Requires the Compose `messaging` profile and HTTPS backend for agent calls. |
| `INVARIANT_EXECUTION_REDIS_ENABLED`, `INVARIANT_REDIS_URL` | Optional Redis acceleration; PostgreSQL remains authoritative. |
| `INVARIANT_LLM_ENCRYPTION_KEY`, `INVARIANT_LLM_ALLOWED_HOSTS` | Stable backend encryption key and hostname allowlist for saved project provider keys. Keep the encryption key secret and stable while ciphertext is stored. |

Do not commit `.env`, provider keys, target secrets, agent credentials, or enrollment secrets. Production settings belong in a managed secret store with a rotation/recovery plan.

## 8. Practical next steps

Before widening beta access, deploy the reviewed checkout, repeat hosted signup and recovery with real email, and run the remaining workspace-isolation and private-target checks with the attested agent. Complete operational alerts and the P1 quality checks. [Hosted runbook](hosted-customer-runbook.md) · [PRD audit](prd-project-audit.md)

Use the [hosted runbook](hosted-customer-runbook.md) for current recovery and teardown, and the [cost analysis](prd-project-audit.md#cost-analysis) for the Sydney estimate and billing snapshot. [P1 setup](p1-runbook.md) · [Release measurements](release-evaluation.md)
