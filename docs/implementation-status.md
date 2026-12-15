# Implementation status before Part 5

Source baseline `488078b` on `master`, reviewed 14 December 2026. The first four parts deliver the end-to-end local functional workflow. Their core behavior is present in source and has executable acceptance checks. Production release criteria and several details from the larger product and interface designs remain open.

- **Verified** means an observable behavior passed in this audit.
- **Implemented, narrower verification** means source supports the behavior, with limited or absent direct coverage.
- **Partial** means a product or design requirement is implemented in part.
- **Planned** means the operational capability is absent. A schema, OpenAPI operation or static mockup may describe it.

## Part 5 pilot follow-up

The single-EC2 pilot runs in Sydney over public HTTPS, with the operator workspace accessible through Systems Manager and data services bound to loopback. The GitHub-hosted clean and breaking workflow runs produced PASS and FAIL respectively and uploaded both redacted reports. The no-worker workflow reached ERROR with zero attempts and failed the gate at the deadline. Both reports were uploaded. The live backup restored the approved baseline and verified clean and breaking replays. Public multi-user browser identity remains outside this pilot. The traceability table below preserves the Parts 1–4 audit at its original baseline. [Part 5 runbook and staging evidence](part-5-deployment-guide.md#staging-verification-record)

## Traceability

| Plan / PRD area | Audit finding | Owning code or checked evidence |
| --- | --- | --- |
| 1 · contracts and bootstrapping | **Verified.** Java reactor, Vite build, Compose health, fresh Flyway V1 + V2, 37 application tables, same-volume restart, scratch DDL. Baseline production contracts retain prospective routes. | Root build files, `compose.yaml`, `backend/src/main/resources/db/migration/` |
| 1 · FR-01, FR-10 | **Verified.** Local session, project and environment writes, stale ETags, immutable fixture history and retirement, invalid paths and pointers. Ten-row import preview gives six ready, two duplicates and two invalid. Concurrent exact confirmation converges and a stale preview causes no partial insert. | Project, environment and fixture packages, first three API smoke scripts |
| 1 · import edge coverage | **Verified at the service boundary.** The standard smoke covers wrong-project and stale confirmation. An isolated SQL-assisted check moved the cutoff into the past and changed a separate preview owner, then verified 409 and 404 respectively, with zero created fixtures. The local UI uses one member identity, so this does not exercise two hosted user sessions. | `FixtureImportService.commit`, `LocalWorkspaceSession.login` |
| 2 · FR-02, FR-05, FR-10 | **Verified.** Four audited review dispositions, separately confirmed approval, old fixture and policy pins survive edit/retirement, incomplete capture remains draft. Exact approval replay and competing stale approval exercised. | `BaselineService`, `ReviewService`, capture-review smoke |
| 2 · FR-03, FR-04, FR-10 | **Verified for functional work.** Local credential resolution, bounded HTTP, selected headers and body redaction, deterministic findings, declared/observed testbed, mutation guard. Required-field removal fails at `/active`; equivalent replay passes and mandatory missing or noncomparable evidence cannot pass. | Agent smoke, capture-review smoke, `LocalExecutor`, `DeterministicComparator`, `ExecutionService` |
| 2 · sampling and equivalence | **Partial.** One functional sample at index 0. Timings are per observation. The operator supplies seed, dependency and settings version and mutation isolation/reset attestations. The application compares evidence supplied by the operator and agent. Automated seed/reset, generic generated-variable substitution, token refresh, repeated samples and latency gating are future work. | `BaselineService.pinCases`, `ExecutionStore.comparable`, `TargetRequest`, `LocalTask` |
| 3 · FR-06, FR-05 | **Verified locally.** Scoped enrollment, bearer HTTPS, transactional outbox, fenced leases and receipts, attempt records, scheduled recovery, bounded safe retries, Redis fallback. The hybrid test uses Compose data services, host-based Java processes and a temporary loopback target. | `DispatchWorker`, `AgentProtocol`, `ExecutionService`, `ExecutionRedis`, hybrid smoke |
| 3 · dispatch and operating limits | **Partial or narrower verification.** Terminal-error notifications use an outbox event on the execution topic. A separate operator dead-letter queue and remediation interface are absent. Single-node Compose and timeout/retry cases give local evidence, with no multi-replica or hosted failover/load measurements. Dispatch-disabled direct execution reconciles on claim rather than a background sweep. | `DispatchWorker`, `LocalExecutionController`, `ExecutionService.claim`; PRD §§7–8 |
| 4 · FR-01/02/05/06/09/10 | **Verified locally.** Real React screens for project and fixture setup, import, agents, capture approval, live and terminal runs, filtered history, exact pointer evidence and redacted exports. The browser script exercises functional paths and a responsive action/focus matrix. | `frontend/src`, `scripts/smoke-browser.mjs` |
| 4 · full freeze | **Partial.** Ignore disposition links to the fixture policy editor. The UI has no prospective re-comparison of a saved finding under an unsaved policy. Supporting CI evidence and diagnosis are disabled or absent. CSS and focus behaviors are covered by selected viewport scenarios, with no full parity audit of all 54 static exports or assistive-technology matrix. | `CasePanels.tsx`, `FixturePanel.tsx`, `App.tsx`, UI freeze |
| API, retention and security boundary | **Partial.** Expiration is enforced in reads, snapshot approval and preview use. There is no scheduled physical deletion of expired observations, previews, receipts or retired baseline copies. Local member sessions have full workspace access. Hosted identity and scoped CI token routes are prospective. | `RunReadService`, `BaselineService`, `FixtureImportService`, `WorkspaceSecurity` |
| 5–7 · FR-08, FR-07, P1 and release targets | **Planned.** AWS, GitHub Actions, PASS-only release integration, hosted credentials, diagnostic processing, repeated measurement, trends and formal quality/performance evaluation. | No infrastructure, workflow or diagnostic runtime in the checkout. See the [plan](implementation-plan.md#implementation-sequence). |

## Design and implementation deviations

| Design expectation | Current choice |
| --- | --- |
| ADD §14 proposes a feature folder hierarchy, independent API/dispatcher/diagnosis profiles and client container. | Current React files are grouped at `frontend/src/`. The backend uses feature packages, with baselines and reports inside `execution`. Dispatch is a conditional component in the same backend process. The worker ships as a Java JAR and its journal uses POSIX file permissions. |
| ADD §15 proposes WebClient, Spring Kafka, Java Persistence API (JPA), TanStack Query, React Router and several test frameworks. | Target HTTP uses Apache HttpClient. Control-plane transport uses JDK HTTP. Dispatch uses direct Kafka clients, repositories use Spring `JdbcClient`, React uses fetch and URL/query helpers, and automation uses Bash/Python and Playwright Core. |
| PRD FR-04 and FR-09 include repeated timing despite the P1 prioritization elsewhere. | Current reports provide observation timing and basic deltas. Repeated sampling, p95 metrics and gating remain P1 under the plan’s proposed split. |
| Plan Part 3 calls for API and agent in Compose. | Docker Compose starts backing services. Integration uses host-based JVMs, TLS and a loopback mock; there is no app/agent container definition in this checkout. |
| ADD §12 expects operational metrics in addition to health. | Actuator health, task/correlation IDs and safe failures exist. An operational metrics dashboard, structured observability stack and hosted retention controls remain open. |
| PRD FR-01 asks for at least ten valid fixtures and FR-03 for a 100-case outcome. | The fixture and execution paths support suites; today's ten-row example exercises six valid unique cases. The audit did not establish either scale acceptance threshold. The 100 duplicate message check measures deduplication rather than case throughput. |

## Technical debt and follow-through

| Item | Consequence and next evidence to collect |
| --- | --- |
| Contract versus runnable profiles | The OpenAPI design has hosted and P1 routes. Actual routes depend on the profile and dispatcher flag. Keep a route/parity inventory and add automated schema-versus-response checks. JSON syntax checks alone do not establish contract conformance. |
| At-least-once delivery and unavoidable uncertainty | Database deduplication gives one durable logical outcome. A timed-out or disconnected HTTP call can already have reached the target. Test idempotent reads on recovery and preserve the mutation failure rule. |
| Data lifecycle | Expired payloads can still occupy disk. Add a separately reviewed purge job with tests for approved/pinned references, active runs, target evidence already expired, and cutoff races. |
| Throughput | Project-row coordination serializes short writes and the packaged worker uses one slot. The aggregate claim API can lease up to ten subject to caps. Measure lock contention, 100/500 case performance and multiple workers before adopting stronger throughput claims. |
| Test granularity | No JUnit, Testcontainers, Vitest or CI test workflow is wired. Script assertions cover broad behavior. Dedicated unit/property cases, partition/restart and clock-boundary tests would isolate regressions faster. |
| Browser review scope | Study the real React app for behavior. Static prototypes and their historical browser review describe target interactions and simulated states. |
| Local sign-out and deployment | React clears its session token in the tab on sign-out. Spring’s logout endpoint is disabled. Local binds and local cookie rules are for development. Establish server-side hosted session lifecycle and access controls as a separate requirement. |
| Build notices | Maven emits deprecation and shaded duplicate-resource/module-info notices. Inspect the dependency tree and agent JAR if packaging or Java upgrades reveal problems. No audit change to packaging was made. |

## Verification record

The [testing guide](study/runbook.md#11-testing-and-debugging) documents the test inputs and gaps. The audit used Java 21, Node 26, Compose with PostgreSQL 17, Kafka 4.1.1 and Redis 7.4, and installed Brave. Tests were applied to a dedicated Compose project and temporary TLS material. Workspace source stayed unchanged.

| Check | Actual result on the audited checkout |
| --- | --- |
| Java and frontend | `./mvnw -B clean verify`, `npm --prefix frontend ci`, `npm --prefix frontend run build` passed. Maven discovered no Java tests. JSON parsing of OpenAPI and Compose configuration validation also passed. |
| Database | Fresh Flyway history showed `1:true` and `2:true`; PostgreSQL reported 37 application tables. Both entries and five test projects remained after shutdown and a second backend startup. The independent draft DDL applied through `psql` to a fresh scratch database. |
| Foundation and capture | Project/environment, fixture, import, agent and local capture/review smoke scripts passed. A separate SQL read verified both retained environment revision rows after retirement. SQL-assisted past expiry and owner mismatch tests rejected the import without writes. The breaking replay pointed to `/active`; incomplete mandatory evidence never passed or enabled approval. |
| Hybrid transport and recovery | Started PostgreSQL and Redis before Kafka. Dispatch and replay succeeded after Kafka came up. Redis terminal progress was present before Redis stopped; subsequent API progress and conservative poll throttling worked through PostgreSQL. A replacement agent claimed safe work under a higher fence. Lost mutation settled once with ERROR. Exact result retries and stale/unauthorized calls behaved as asserted by the script. |
| Kafka duplicate test | Re-published 100 copies of a settled dispatch event ID. The consumer group reached the new end offset with zero lag. Before and after SQL counts for tasks, task results and attempt receipts matched. This extra broker check used an isolated audit harness outside the repository. |
| Browser | Passed on a fresh database in Brave at 1440, 834 and 390 px. Verified passing and breaking replays, exact field evidence, responsive actions, return focus, import, filters, paginated history, redacted reports, empty/pending/invalid states, browser/agent offline and a synthetic 503 with recovery. An initial run on the database already populated by API tests timed out at “New project”. The script assumes the fresh-workspace Projects landing view, while a populated workspace defaults to Overview. The isolated rerun passed without code changes. |

Implemented but unverified this pass include active evidence expiry and snapshot retention at a cutoff, physical durability across broker/backend failure at specific transaction boundaries, multi-replica contention, and a full accessibility and OpenAPI-conformance suite. No AWS or release gate tests apply to this checkout.
