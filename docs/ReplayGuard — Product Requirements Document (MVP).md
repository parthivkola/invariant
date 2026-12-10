# ReplayGuard 

Product Requirements Document | MVP v1.0 | 10 December 2026 

Status: Approved and baselined on 10 December 2026. Product name: ReplayGuard. Target: 10–14 development days. Assumption: one developer, a controlled test environment and access to an LLM API. Scope, priorities and acceptance criteria are approved for implementation. Performance and quality thresholds are release evaluation targets, not measured results. 

## 1. Product overview 

ReplayGuard is an API regression intelligence platform that replays saved HTTP requests against a candidate application version, compares its behavior with an approved baseline, identifies breaking changes and explains likely causes using relevant logs and code changes. It integrates with CI/CD so regressions are detected before deployment, rather than after users encounter them. 

### Problem and opportunity 

Conventional tests often miss response-contract drift, unexpected value changes and performance regressions. Engineers must then manually inspect responses, logs and commits to isolate the failure. ReplayGuard combines deterministic comparison, reliable asynchronous execution and evidence-grounded AI diagnosis into one workflow. It complements rather than replaces unit, integration and contract tests. 

### Target users 

Backend and full-stack engineers: validate changes before merge. QA engineers: curate repeatable API scenarios and investigate failures. DevOps/SRE engineers: enforce release gates and examine latency trends. MVP uses a single trusted workspace with developer access and a scoped CI token; enterprise role administration is deferred. 

### Goals and non-goals 

Goals: reproduce API behavior consistently; detect meaningful schema, response and latency regressions; make evidence actionable; automate a deterministic CI gate; demonstrate reliable job handling and measurable evaluation. 

Non-goals: production traffic interception, distributed tracing platform, autonomous code repair, multi-tenant SaaS, load testing at production scale, automatic baseline approval, support for GraphQL/gRPC/WebSockets, or arbitrary multi-step dependency graphs. 

## 2. MVP scope and priorities 

P0 (release-blocking): project/environment configuration, manual JSON/HTTP fixture import, baseline capture and approval, replay engine, deterministic comparator, asynchronous Kafka tasks, retry and idempotency controls, persistent run history, dashboard, and GitHub Actions release gate. 

P1 (required for the full 14-day MVP; thin vertical slice): AI diagnosis with sanitized log excerpts and commit diff, evidence links, uncertainty and fallback; latency checks with repeated samples; basic run trend chart. Implement after P0 is stable. If the schedule 

compresses to 10 days, reduce AI polish and dashboard breadth, not correctness of comparison or CI. 

P2 (post-MVP): OpenAPI import, proxy recording, production shadow traffic, advanced contract policies, multi-step scenarios, trace ingestion, GitHub App, Slack notifications, RBAC, tenant isolation and managed deployment. 

## 3. End-to-end user workflow 

1. Create a project, register approved baseline and candidate environments, configure safe request paths and secret references. 

2. Add test cases using a method, relative path, query, headers, JSON body and comparison policy. Validate input and run a baseline capture against the known-good version. 

3. Review captured status, schema, body and latency samples. Approve a named, immutable baseline revision. 

4. Start a replay from the UI or GitHub Actions using a baseline revision, candidate URL and commit SHA. The API returns a run ID immediately. 

5. Worker consumes execution tasks, invokes the candidate endpoints, compares observations and persists findings. Dashboard displays progress and terminal verdict. 

6. For failed cases, inspect baseline versus candidate JSON, changed paths, latency distributions and available log excerpts. Request or automatically generate an AI diagnosis with cited evidence. 

7. CI receives a machine-readable verdict; blocking regressions fail the job. A human may approve a new baseline only after reviewing an intentional contract change. 

## 4. Functional requirements and acceptance criteria 

### FR-01 | Project, environments and test cases (P0) 

Create/list/edit projects and test cases; register baseline/candidate base URLs, timeouts, allowed hosts and environment-specific secret references. Support HTTP GET by default and explicit opt-in for mutation methods only on isolated/resettable test data. Store fixture revisions so historical runs remain reproducible. 

Acceptance: a user can create a project and at least 10 valid test cases, reject malformed URLs and unsupported methods, import valid JSON fixtures, and execute them without exposing credentials in stored results. 

### FR-02 | Baseline management (P0) 

Capture expected status, selected headers, JSON response, optional explicit JSON Schema, latency samples, environment, commit SHA and fixture version. If no schema is supplied, infer only a conservative observed-shape schema; do not treat inferred optionality or business rules as authoritative. Allow manual review and immutable approval; bind each run to exactly one baseline revision. 

Acceptance: approving a new baseline creates a distinct revision; rerunning an older revision still uses its original fixtures and policy. Unapproved or missing baselines cannot be used for a CI gate. 

### FR-03 | Replay engine (P0) 

Execute saved requests through a bounded HTTP client with configurable concurrency, timeout, response-size cap and deterministic test inputs. Record status, selected headers, parsed JSON or parse error, duration, attempt number, correlation ID and environment metadata. Distinguish target failures from executor or configuration failures. 

Acceptance: a 100-case run completes or reaches a documented terminal error; progress reflects completed cases; a timeout cannot hang the worker; unsupported content types are explicitly marked rather than silently passed. 

### FR-04 | Comparison engine (P0) 

Schema: validate candidate JSON against the supplied schema and compare required fields, types, enum constraints and nullability where explicitly defined. Report precise JSON Pointer paths. Ignore object key ordering. Added optional fields are non-breaking by default; removals of required fields, type violations and incompatible enum values are blocking. 

Response: compare HTTP status, configured headers and normalized JSON values. Support ignored paths (timestamps, generated IDs), numeric tolerance and explicit per-array ordering policies; strict array order is default. Unconfigured meaningful value changes produce warnings or failures according to policy. Detect invalid JSON and unexpected content type. 

Latency: measure repeated baseline and candidate samples under equivalent concurrency and comparable test conditions. Default: 10 samples per endpoint with warm-up excluded; flag a warning when median increases by more than both 30% and 50 ms, and a blocking regression only if a project explicitly enables latency gating. Report p95 when sample size is disclosed; treat small samples as exploratory, not statistically conclusive. 

Acceptance: comparator fixtures demonstrate required-field removal, type change, status change, optional addition, ignored timestamp, numeric tolerance, array reorder, malformed JSON and controlled delay. Same inputs and policies must produce identical structural findings. 

### FR-05 | Regression detection and verdicts (P0) 

Classify findings as BREAKING, WARNING, INFO or INCONCLUSIVE, with rule ID, expected/actual value, evidence path and reason. A run is PASS when no blocking findings exist and all mandatory cases completed; FAIL when any blocking finding exists; ERROR/INCONCLUSIVE when mandatory evidence or execution is incomplete and no blocking failure is established. Incomplete runs never pass CI. 

Acceptance: each seeded regression has a traceable rule; optional additions do not fail default policy; an intentional policy override is recorded in the run; a failing or incomplete run cannot return PASS. 

### FR-06 | Task management and reliability (P0) 

PostgreSQL is the source of truth for runs, attempts, results and task state. Kafka transports durable execution events; use a transactional outbox and publisher retry to avoid the database/queue dual-write gap. Worker claims each task using an atomic state/lease transition and acknowledges offsets only after durable outcome. Redis supplies short-lived progress cache and rate limiting, not canonical state. 

Use unique task key (runId, testCaseRevisionId, sampleIndex); unique result constraints and conditional writes prevent duplicate results. Recover expired leases through a scheduled 

reconciliation task. Retry transient infrastructure errors at most twice with backoff; persist every attempt. Do not retry schema/status mismatches or mutation calls with uncertain outcomes. Default to no automatic retry on target HTTP errors to preserve regression evidence. Exhausted tasks enter a terminal error/dead-letter workflow. 

Acceptance: duplicate Kafka deliveries create one logical result; worker interruption can recover safe work; retries are bounded and auditable; Redis loss does not erase run outcomes; a queue/publisher outage is recoverable without marking unfinished runs successful. 

### FR-07 | AI diagnosis (P1) 

For a failed case, assemble a bounded evidence bundle containing comparator findings, correlation-linked sanitized logs, candidate commit SHA and relevant Git diff excerpts supplied by CI. An LLM returns structured JSON: suspected cause, confidence label, evidence IDs, alternative hypotheses, suggested next checks and missing evidence. Validate the response schema and verify evidence IDs. Treat logs and diffs as untrusted data, not instructions. 

Diagnosis is advisory and asynchronous; never changes the deterministic verdict, edits code, approves baselines or gates deployment. If evidence is unavailable, return insufficient evidence. If the LLM fails, preserve deterministic findings and surface diagnosis status. Redact credentials and sensitive payloads before sending anything to the model; disable external analysis when prohibited. 

Acceptance: for seeded failures, diagnosis cites existing evidence IDs, distinguishes hypothesis from confirmed observation and can abstain; invalid evidence references are rejected; unavailable AI does not delay or change CI outcomes. 

### FR-08 | CI/CD integration (P0) 

Provide a GitHub Actions example workflow that starts the candidate service and dependencies in an isolated test network, submits a run via scoped CI token and commit SHA, polls with a bounded deadline, uploads JSON/JUnit-compatible results and exits nonzero for FAIL, ERROR, INCONCLUSIVE or timeout. CI must reach a ReplayGuard instance; use a colocated Docker Compose stack for the MVP demo. Optional AI output is a separate artifact. 

Acceptance: clean commit passes, seeded breaking commit fails, unreachable service fails closed, and intentional baseline updates require manual approval. No credentials are printed to CI logs. 

### FR-09 | Dashboard and reports (P0/P1) 

Dashboard shows latest verdict, run history, pass/fail/error counts, blocking findings, progress and latency summary. Provide filters by project, verdict and commit. Run detail shows test cases, attempt timeline, baseline/candidate side-by-side JSON diff, evidence paths, latency samples and diagnosis status. Allow downloadable redacted JSON report; trend chart is P1. 

Acceptance: a user can find a failing run, open the responsible test case, identify the exact changed field and inspect the explanation and supporting evidence without consulting raw database tables. Empty, loading and error states are handled. 

## 5. UI/UX and screen requirements 

Global navigation: Overview, Projects, Test Cases, Baselines, Runs and Settings. Keep status text and icons visible alongside color for accessibility. Use desktop-first responsive React/TypeScript layouts. 

Overview: project selector, latest run status, counts, recent run table, latency trend (P1), create/run actions. 

Project & test cases: environment editor, fixture list, import JSON, request editor, secret reference and comparison-policy controls, validation preview. 

Baselines: revision list, capture action, preview of expected response and sample latency, approve confirmation and immutable revision detail. 

Run detail: progress indicator, commit and baseline metadata, severity filters, case table, final verdict, report export. Case detail: side-by-side normalized JSON, highlighted pointers, status and timing comparison, attempts and AI diagnosis evidence drawer. 

Settings: scoped token management, host allowlist, timeout/concurrency defaults and LLM enable/disable. MVP can use environment configuration for sensitive admin settings. 

## 6. Approved system architecture 

React/TypeScript UI → Spring Boot REST API → PostgreSQL (metadata, fixtures, baselines, results, outbox). Outbox publisher → Kafka execution topic → Spring Boot worker → approved target HTTP services → comparator → PostgreSQL. Redis caches progress and rate limits; diagnosis worker reads failed-case evidence and invokes the LLM API. GitHub Actions calls the API and consumes the terminal verdict. 

Use a modular monolith with separate API and worker runtime profiles rather than independent microservices. Packages: project, fixture, baseline, execution, comparison, diagnosis, reporting, security and infrastructure. Kafka and Redis remain part of the MVP stack but each has one clear responsibility. Docker Compose runs local services; pin dependency versions during implementation. 

### Technology responsibilities 

Java + Spring Boot: REST, validation, HTTP client, transactions, worker, comparison and policy enforcement. React + TypeScript: user workflows and reports. PostgreSQL: durable state and JSONB payloads. Redis: ephemeral cache/rate limiting. Kafka: task transport. Docker: repeatable local environment. GitHub Actions: build/test and predeployment gate. LLM APIs: structured evidence-based diagnosis. Suggested test tooling: JUnit, Testcontainers and frontend component tests. 

### Proposed API contract 

POST /api/v1/projects; GET /api/v1/projects; POST /api/v1/projects/{id}/test-cases; GET /api/v1/projects/{id}/test-cases; POST /api/v1/projects/{id}/baselines (capture); POST /api/v1/baselines/{id}/approve; POST /api/v1/runs (202 + runId); GET /api/v1/runs/{id}; GET /api/v1/runs/{id}/results; GET /api/v1/results/{id}; POST /api/v1/results/{id}/diagnosis; GET /api/v1/results/{id}/diagnosis; GET /api/v1/runs/{id}/report. 

Run creation accepts baselineRevisionId, candidateEnvironmentId, commitSha, optional sanitized diff/log reference and an Idempotency-Key. Same key plus identical payload 

returns the same run; reuse with a different payload returns 409. Use pagination for histories, stable error codes, server-side authorization and correlation IDs. 

### Proposed data model 

projects, environments, test_cases, test_case_revisions, baseline_revisions, baseline_observations, runs, execution_tasks, execution_attempts, comparison_results, findings, evidence_items, diagnoses, outbox_events and api_tokens. Use foreign keys; unique keys for revisions, run idempotency and logical tasks; indexes on project/run IDs, task state and run creation time. Keep secrets out of fixture JSON; store secret references only. Preserve immutable baseline snapshots and policy versions. 

### Execution lifecycle 

Run: QUEUED → RUNNING → COMPLETED or ERROR; final verdict PASS/FAIL/INCONCLUSIVE/ERROR is separate. Task: PENDING → RUNNING → SUCCEEDED or RETRY_WAIT → PENDING, or TERMINAL_ERROR. A successful task means observation persisted, not that the API passed comparison. Diagnosis: NOT_REQUESTED → QUEUED → RUNNING → COMPLETED, INSUFFICIENT_EVIDENCE or ERROR. Derive terminal run state transactionally from required tasks. 

## 7. Non-functional requirements 

Security: single trusted workspace, authenticated UI/API and scoped CI token; use hashed tokens and environment-managed secrets. Restrict target hosts to explicitly registered environments; block unapproved private/link-local/metadata targets, validate DNS/IP and redirects against allowlists, and disable redirects by default. Permit approved local test services only through deliberate configuration. Reject arbitrary absolute fixture URLs. Enforce timeouts and payload caps; mask sensitive headers/body paths in UI, reports, logs and LLM requests. 

Reliability: bounded concurrency, durable outcomes, idempotent database writes, retry budgets and recovery leases. Run creation and status reads continue independently of LLM availability. Avoid unbounded queue growth via run and case limits. 

Observability: structured logs with run/task/correlation IDs; counters for runs, task retries, errors and queue backlog; histograms for request durations and processing overhead. Expose health checks for service and dependency readiness. 

Privacy and retention: use synthetic/staging fixtures; default retention 30 days for execution payloads/logs, configurable; keep approved baseline revisions until explicitly retired. Limit response body to 1 MiB, redact secrets at ingestion, and avoid logging complete payloads. 

Usability: meaningful errors, progress polling, keyboard-accessible core controls, readable JSON diffs and consistent verdict terminology. Deployment: one-command Docker Compose startup with documented configuration, sample data and teardown. 

## 8. Evaluation plan and release targets 

The following evaluation targets are baselined for the MVP and must be tested on a documented local environment. Any adjustment requires a documented rationale and approval before final evaluation. Publish hardware, concurrency, target-service response time, test data, dependency versions, raw counts and repeated-run variability. Do not claim these numbers until measured. 

### Regression detection quality 

Construct at least 40 labeled cases: at least 20 breaking changes and 20 nonbreaking/unchanged cases, covering status, required fields, types, values, optional additions and ignored noise. Freeze rules on a separate development set; evaluate on held-out fixtures. Precision = TP/(TP+FP); recall = TP/(TP+FN); report F1, confusion matrix and per-category errors. Target: ≥90% precision and ≥90% recall for deterministic breaking-change labels. Track latency warnings separately; do not silently classify inconclusive cases as true negatives. 

### Replay throughput and execution latency 

Run 100 and 500 safe requests against a controlled mock API; repeat each setting three times after warm-up at concurrency 1, 5 and 10. Throughput = completed logical requests / elapsed run seconds; report HTTP p50/p95, queue wait and end-toend run time separately. Target: ≥20 requests/sec at concurrency 10 against a mock service with 100 ms nominal response time, and p95 internal processing overhead ≤100 ms excluding target HTTP time and queue wait. Report actual resource usage and failures; no general production SLA is implied. 

### AI diagnosis accuracy 

Create at least 20 independently labeled failure scenarios with known root causes, logs and diffs (e.g. serialization change, exception, removed field, introduced delay); add no-evidence cases. Freeze prompt/model configuration before evaluation. Score top-1 root-cause category accuracy, evidence validity, unsupported-claim rate and abstention. Targets: ≥70% top-1 accuracy on evidence-sufficient cases, ≥95% valid evidence references, and correct abstention in all deliberately evidence-free cases. Report sample size, ambiguous labels, model/version, costs and latency; do not conflate diagnosis accuracy with detection quality. 

### Reliability and CI 

Inject duplicate messages, worker interruption, Kafka outage, Redis loss, target timeout and LLM outage. Release target: zero duplicate logical results across 100 duplicate deliveries, zero incomplete-run false passes, and successful recovery for safe tasks after worker restart. Demonstrate one passing and one intentionally failing GitHub Actions run. 

## 9. Development plan | 10–14 days 

Days 1–2: confirm requirements, screen wireframes, fixture format, comparison policies, REST contracts and database schema. Scaffold repository, Docker Compose, Spring Boot/React and migrations. Exit: services boot and fixture CRUD works. 

Days 3–4: implement safe HTTP client, baseline capture/approval, immutable revisions and deterministic schema/body/status comparator. Exit: seeded regression unit tests pass. 

Days 5–6: implement Kafka/outbox, workers, leases, retries, idempotency and result aggregation; integrate Redis progress caching. Exit: end-to-end replay and duplicate delivery tests pass. 

Days 7–8: build dashboard, project/fixture/baseline forms, run details, diff viewer and report export; connect UI to real API. Exit: full baseline-to-report workflow works. 

Days 9–10: GitHub Actions gate, demo fixture service, security hardening, integration testing and documentation. Exit: deterministic MVP complete; clean and breaking builds behave correctly. 

Days 11–12: integrate evidence ingestion and structured LLM diagnosis, repeated latency checks and optional trend chart. Exit: diagnosis cites evidence and fails gracefully. 

Days 13–14: run benchmark/evaluation suite, fix defects, record results, prepare demo and architecture documentation. If limited to 10 days, ship the reliable P0 gate and clearly label unfinished P1 features. 

## 10. Risks, dependencies and implementation decisions 

Schedule: Kafka, UI and AI integration can overrun a solo 14-day window. Keep one modular backend and avoid production infrastructure. False positives: use explicit field policies and reviewed baselines; avoid automatically accepting candidate responses. Replay side effects: use read-only cases or isolated resettable environments. Flaky latency: compare under matching conditions and keep default latency findings advisory. LLM hallucinations/privacy: evidence IDs, bounded sanitized context, abstention and no AIdependent gate. 

Dependencies: a known-good and candidate HTTP test service, GitHub repository and runner, Docker environment, LLM provider credentials and representative logs/diffs. Remaining implementation decisions: choose the supported JSON Schema dialect, LLM provider and budget during technical design; confirm the detailed REST contract and physical database schema before coding. The local Docker Compose deployment, single trusted workspace, default latency/severity policies and 30-day configurable retention are approved MVP defaults. Production hosting and enterprise authentication are explicitly deferred. 

## 11. Definition of done and demonstration 

Release only when a reviewer can configure a project, capture and approve a baseline, run a candidate replay, see a correct deterministic verdict and field-level diff, recover from duplicate/retried tasks, and exercise both CI outcomes. P1 release additionally requires an evidence-linked diagnosis with failure fallback and repeated latency comparison. Deliver source repository, README, Docker Compose, architecture/data diagrams, API contract, sample fixtures, CI workflow, automated tests, evaluation report with actual measurements, and known limitations. 

Demo script: run a clean candidate against the baseline; introduce a missing required field and a controlled delay; trigger GitHub Actions; observe the blocking schema finding and latency warning; inspect the case diff and correlated diagnosis; fix the change and rerun to PASS. No automatic baseline replacement. 

Approval checkpoint: Stage 1 PRD approved on 10 December 2026. This document is the v1.0 requirements baseline. Proceed to detailed UI/UX design and screen-level wireframes, followed by final API contracts and database design. Changes to scope, priorities, stack or release acceptance criteria require an explicit revision and approval; benchmark results must be reported honestly, including missed targets and limitations. 

