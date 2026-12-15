# 9. Current architecture and execution flows

The Spring Boot application is a modular monolith. Separate feature packages collaborate in one application process and share database transactions. The Java agent is an independent process that can reach the controlled target from its own network. Infrastructure in `compose.yaml` runs in containers. For this repository's local path, start the Java processes and Vite on the host.

```mermaid
flowchart LR
  B[Browser and React] -->|Same-origin API and health| V[Vite proxy]
  V -->|HTTP or trusted local HTTPS| C[Spring Boot control plane]
  C -->|JDBC with SQL transactions| P[(PostgreSQL 17)]
  C <-->|Opaque outbox IDs and offset acknowledgements| K[(Kafka optional)]
  C -->|Terminal progress and poll counters| R[(Redis optional)]
  A[Java worker] -->|Outbound HTTPS enrollment claim heartbeat result| C
  A -->|Bounded target HTTP and local credentials| T[Controlled API]
  L[Shared comparison JAR] -.-> A
  L -.-> C
```

## Startup, requests and shutdown

```mermaid
flowchart TD
  DB[Compose creates loopback listeners and named DB volume] --> J[Java starts InvariantApplication]
  J --> S[Spring resolves YAML and environment]
  S --> F[Flyway applies and validates migrations]
  F --> H[Actuator health and web endpoints]
  S --> M{Dispatcher enabled}
  M -->|Yes| D[DispatchWorker schedules publish consume reconcile]
  M -->|No with local profile| E[LocalExecutionController claims directly]
  H --> V[Vite proxies browser API and health]
  D --> A[Agent enrolls and polls from host]
```

- The Maven backend JAR launches `InvariantApplication.main`. Component scanning wires controllers, services and repositories. Boot sets up the embedded servlet server, connection pool, Flyway and Actuator. `application.yml` sets defaults and `application-local-workspace.yml` permits the developer session cookie on local HTTP. Flyway uses `public.flyway_schema_history` and initializes application tables under `invariant`.
- Requests acquire or receive an `X-Correlation-Id` in `CorrelationFilter`. The workspace security chain requires a member session and a cross-site request forgery (CSRF) token on writes. The agent route chain is stateless. `AgentController` enforces HTTPS and `AgentProtocol` checks the bearer credential and version under current scope.
- A controller maps the HTTP method, path and headers to a service. `ApiInput` bounds JSON and rejects unexpected properties where the caller declares an object shape. `JdbcClient` binds values as parameters. Service exceptions roll back the transaction and known failures become an `ApiError` with code, message, safe path details and correlation ID. A failing health check and a failing application request answer different questions.
- Shutdown of the Spring context stops scheduling and `DispatchWorker.close` closes Kafka clients. Spring manages the servlet server and pool. The agent HTTP clients close after their work scopes. An in-flight target operation may have reached the target at shutdown. Durable state and expiry rules determine recovery. Vite shutdown stops the UI proxy. Compose `down` preserves its named volume by default.

## From editing a fixture to an approved baseline

```mermaid
sequenceDiagram
  participant Browser
  participant API
  participant DB as PostgreSQL
  participant Worker as Java agent
  participant Target as Known-good API
  Browser->>API: Validate and append fixture revision
  API->>DB: Check If-Match and save immutable revision
  Browser->>API: POST project baselines with key and testbed
  API->>DB: Save draft, run, pinned cases, tasks and outbox
  API-->>Browser: 202 and run location
  Worker->>API: Claim after dispatch readiness
  API-->>Worker: Pinned task and fence
  Worker->>Target: Authorized bounded GET /health
  Target-->>Worker: 200 and {"active":true}
  Worker->>API: Sanitized observation and testbed
  API->>DB: Atomic result, receipt and capture status
  Browser->>API: Review and approve with confirmation and If-Match
  API->>DB: Copy usable observations and approve draft
  API-->>Browser: Approved baseline and new ETag
```

Run this with fixture `Health contract`, required boolean `active`, known-good alias `known` and candidate alias `candidate`. A capture selects the latest active eligible revisions at scheduling. The approved ID is the draft's ID after transition. A later capture and approval create another baseline ID. A subsequent fixture edit to `/ready` becomes revision 2 and does not alter the approved manifest. A candidate replay pins the current candidate environment revision and follows the capture's fixture and comparison/redaction versions. When candidate `/health` omits `active`, the control plane persists a blocking finding at `/active`.

## Dispatch, retries and the canonical verdict

```mermaid
sequenceDiagram
  participant DB as PostgreSQL
  participant D as DispatchWorker
  participant K as Kafka
  participant A as Java agent
  participant API
  D->>DB: Lease eligible outbox rows, commit
  D->>K: Publish event ID
  D->>DB: Mark published under matching claim
  K-->>D: Deliver event ID
  D->>DB: Mark task dispatch ready and commit
  D->>K: Acknowledge offset
  A->>API: Claim scoped capacity
  API->>DB: Lock project, create attempt and fence
  API-->>A: Lease and pinned data
  A->>API: Renew task lease before target request
  A->>API: Submit sanitized payload and idempotency key
  API->>DB: Recompute comparison, store result and receipt
  Note over A,API: If acknowledgement is lost, resend saved payload and key
  A->>API: Resend same attempt, fence, key and payload
  API-->>A: Original receipt
```

The browser polls the run and result resources while the status is active. Progress counts terminal cases and logical tasks independently. Attempts can increase without changing the planned total. A case settles after all its logical tasks settle. Replay verdict precedence is `FAIL` for any established blocker, then `ERROR` for mandatory execution failure, then `INCONCLUSIVE` for incomplete mandatory evidence, then `PASS`. Capture has approval readiness and no replay verdict. A task whose lease expires can settle or enter `RETRY_WAIT`. On safe recovery the new claim receives a higher fence. Lost mutation attempts record `MAY_HAVE_REACHED_TARGET` and settle with an error.

## Active persistence relationships

```mermaid
erDiagram
  PROJECTS ||--o{ ENVIRONMENTS : owns
  ENVIRONMENTS ||--|{ ENVIRONMENT_REVISIONS : versions
  PROJECTS ||--o{ TEST_CASES : owns
  TEST_CASES ||--|{ TEST_CASE_REVISIONS : versions
  PROJECTS ||--o{ REDACTION_POLICY_REVISIONS : owns
  PROJECTS ||--o{ BASELINE_REVISIONS : owns
  BASELINE_REVISIONS ||--o{ RUNS : capture_and_replay
  BASELINE_REVISIONS ||--o{ BASELINE_OBSERVATIONS : owns_snapshot
  ENVIRONMENT_REVISIONS ||--o{ RUNS : pinned_by
  REDACTION_POLICY_REVISIONS ||--o{ RUNS : pinned_by
  RUNS ||--|{ RUN_CASES : plans
  TEST_CASE_REVISIONS ||--o{ RUN_CASES : pinned_by
  RUN_CASES ||--|{ EXECUTION_TASKS : plans
  EXECUTION_TASKS ||--o{ EXECUTION_ATTEMPTS : records
  EXECUTION_AGENTS ||--o{ EXECUTION_ATTEMPTS : claims
  EXECUTION_ATTEMPTS ||--o| ATTEMPT_RECEIPTS : acknowledges
  EXECUTION_TASKS ||--o| TASK_RESULTS : settles_with
  TASK_RESULTS ||--o| TASK_OBSERVATIONS : has_payload
  RUN_CASES ||--o{ FINDINGS : reports
  RUNS ||--o{ OUTBOX_EVENTS : dispatches
```

Foreign keys commonly include `project_id` even with unique public IDs. This guards cross-project relationships in a way that a lookup by ID alone cannot establish. Durable summaries, findings, and attempt metadata remain readable as ordinary evidence reaches its cutoff. Approved snapshot copies have separate reads. See the [database guide](../database/README.md) for all table families and write transactions and the [status audit](../implementation-status.md) for physical purge and P1 boundaries.
