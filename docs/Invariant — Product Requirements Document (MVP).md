# Invariant

## Product Requirements Document | MVP v1.4 | 15 December 2026

Status: v1.4 clarifies that customer access includes public self-registration, not only operator-issued Cognito accounts. It adds a coherent branded sign-in/onboarding experience and an importable demo project. The v1.3 hosting model remains: one cost-conscious Invariant-operated AWS control plane serves multiple customer workspaces; customers authenticate to Invariant and run agents in their own network or CI. Use an Amazon Cognito user pool as the OIDC identity provider, with a server-side authorization-code flow and secure application session; do not create an identity pool because clients do not need direct AWS credentials. The original Sydney pilot was decommissioned. A replacement Sydney beta is live with public signup enabled. See implementation status for actual acceptance results. Requirements below describe the target, not current operational availability. The earlier 10–14 day estimate is no longer valid; re-estimate remaining work.

# 1\. Product overview

Invariant is an API regression intelligence platform that replays saved HTTP requests against a candidate application version, compares its behavior with an approved baseline, identifies breaking changes and explains likely causes using relevant logs and code changes. It integrates with CI/CD so regressions are detected before deployment, rather than after users encounter them. Invariant operates one public HTTPS control plane on AWS for all customers. Each customer signs in to that service and runs one or more client-side execution agents inside their own network or CI. Customers do not deploy an Invariant control plane or AWS data services.

## Problem and opportunity

Conventional tests often miss response-contract drift, unexpected value changes and performance regressions. Engineers must then manually inspect responses, logs and commits to isolate the failure. Invariant combines deterministic comparison, reliable asynchronous execution and evidence-grounded AI diagnosis into one workflow. It complements rather than replaces unit, integration and contract tests.

## Target users

Backend and full-stack engineers validate changes before merge. QA engineers curate repeatable API scenarios and investigate failures. DevOps/SRE engineers enforce release gates and examine latency trends. Each customer organization has an isolated workspace, authenticated team members, projects, environments, fixtures, agents and CI credentials. Fine-grained enterprise role administration and organization-wide policy controls are deferred; basic workspace membership and owner/member permissions are required.

## Goals and non-goals

Goals: reproduce API behavior consistently; detect meaningful schema, response and latency regressions; make evidence actionable; automate a deterministic CI gate; provide one centrally operated service with authenticated, isolated customer workspaces; demonstrate reliable job handling and measurable evaluation.

Non-goals: production traffic interception, hosting or provisioning client applications, distributed tracing, autonomous repair, enterprise-customizable role hierarchies, production-scale load testing, automatic baseline approval, GraphQL/gRPC/WebSockets and arbitrary multi-step dependency graphs. Customer workspace isolation is in scope; enterprise governance and a customer's application hosting are not.

# 2\. MVP scope and priorities

P0 (release-blocking): authenticated customer identity and workspace membership; tenant isolation across APIs, database access, background work, reports and exports; secure customer onboarding; project/environment configuration; manual JSON/HTTP fixture import; baseline capture and approval; replay engine; deterministic comparator; asynchronous Kafka tasks; retry and idempotency controls; persistent run history; dashboard; and GitHub Actions release gate. The service is one AWS-hosted control plane. Customer agents run in customer-controlled compute, enroll with project/environment scope, claim work over outbound HTTPS, use local credentials, submit sanitized results and recover safely from failures. Customers do not need AWS accounts or AWS deployments to use Invariant.

P1 (required for the full 14-day MVP; thin vertical slice): AI diagnosis with sanitized log excerpts and commit diff, evidence links, uncertainty and fallback; latency checks with repeated samples; basic run trend chart. Implement after P0 is stable. If the schedule compresses to 10 days, reduce AI polish and dashboard breadth, not correctness of comparison or CI.

P2 (post-MVP): intelligent test generation, simultaneous two-target differential execution, OpenAPI import, proxy recording, production shadow traffic, advanced contract policies, multi-step scenarios, trace ingestion, GitHub App, Slack notifications, fine-grained RBAC, enterprise agent fleet management and managed client application provisioning.

# 3\. End-to-end user workflow

1\. A customer visits the public Invariant site and chooses **Create account** or **Sign in**. New customers self-register with a verified email through Cognito and return to a branded Invariant experience. Authentication alone does not grant access to an existing workspace. A first-time user can create a workspace and becomes its owner, or accept a valid workspace invitation. Workspace owners can invite teammates later. The owner creates a project and reference/candidate environments. They download an Invariant-published, versioned and verifiable agent package or use a documented CI action/container. The owner creates a short-lived enrollment secret scoped to the project and selected environments, then delivers it securely to the agent host. The customer configures target URLs and secret references locally. Client or CI starts and seeds target applications; Invariant does not provision them. The customer does not create an AWS account or deploy Invariant infrastructure.

2\. Add test cases using a method, relative path, query, headers, JSON body and comparison policy. Validate input and run a baseline capture against the known-good version.

3\. Review captured status, schema, body and latency samples. Approve a named, immutable baseline revision.

4\. Start replay from UI or GitHub Actions with baseline revision, candidate environment ID and commit SHA; return a run ID. CI starts the candidate and its dependencies before submission, then launches an authorized agent in the same network. Credentials and agent permissions are limited to the customer's workspace, project, environment bindings and (for CI agents) the submitted run.

5\. Cloud dispatch consumes Kafka events and makes durable tasks available. Client agent claims tasks over outbound HTTPS, resolves local target configuration and credentials, executes and compares using pinned policies, redacts results and submits them to the control plane. Dashboard displays progress and terminal verdict.

6\. For failed cases, inspect baseline versus candidate JSON, changed paths, latency distributions and available log excerpts. Request or automatically generate an AI diagnosis with cited evidence.

7\. CI receives a machine-readable verdict; blocking regressions fail the job. A human may approve a new baseline only after reviewing an intentional contract change.

# 4\. Functional requirements and acceptance criteria

## FR-00 \| Customer identity, workspace access and tenant isolation (P0)

Provide a public HTTPS site with distinct **Create account** and **Sign in** actions. Allow self-service Cognito registration using verified email and the server-side OIDC authorization-code flow. Keep the browser on a secure, server-managed application session; the backend validates the identity-provider response and maps its stable subject to an Invariant user. The authentication screens and return path must look and read as one Invariant onboarding flow; if Cognito renders credential screens, apply Invariant branding and explain email verification and password setup. Do not put a Cognito app-client secret in browser code or give browsers AWS credentials.

Authentication is separate from workspace membership. A newly verified user with no memberships is offered two clear next steps: create a workspace (becoming its `OWNER`) or accept an invitation. Do not present invitation acceptance as a required post-login action. Show it when the user follows an invitation link; otherwise keep “Have an invitation?” as an optional secondary action. Never grant workspace access because a user knows its ID. Owners can invite/revoke members, manage workspace projects, issue/revoke project agent enrollments and CI credentials; members can use only granted operations. Support invitation expiry, acceptance, revocation, and owner recovery without exposing another tenant's records.

Every tenant-owned row and operation must be scoped to the authenticated workspace. Enforce ownership in API authorization and data access, including nested resources, pagination/counts, import previews, idempotency receipts, background tasks, evidence, reports, downloads, diagnosis and audit events. Do not trust a workspace/project ID supplied by the browser as proof of access. Separate system operators from customer members; operator access must be audited and use a private administrative path.

Acceptance: two independent customer workspaces cannot read, infer through counts, mutate, enroll agents against, or download each other's data. Repeat these checks for browser, CI token, agent, report/export, import commit, background execution and retry paths. A missing or revoked membership denies access. No customer can create or manage AWS infrastructure through this product.

Public-access acceptance: a new person can register without an operator creating their account, verify email, sign in, create an initial workspace, and reach an empty project view. A second new person can do the same without seeing the first workspace. An invited teammate can register independently and accept only a matching, unexpired invitation. Ordinary sign-in never forces invitation entry. Password reset, sign-out, expired invitation and unverified-email states are understandable and recoverable. Verify the callback/session security, abuse limits, tenant quotas and cross-tenant denials before enabling registration on a deployed service.

## FR-01 \| Project, environments and test cases (P0)

Within the authenticated workspace, create/list/edit projects and test cases; register environment aliases, agent routing, timeouts, allowed hosts and secret reference names. Actual target URLs may be mapped locally (including localhost); target credentials never enter the hosted control plane. GET by default; mutations require isolated/resettable test data. Store immutable fixture revisions. Every resource belongs to exactly one customer workspace and cannot be transferred by changing a request ID.

Acceptance: a user can create a project and at least 10 valid test cases, reject malformed URLs and unsupported methods, import valid JSON fixtures, and execute them without exposing credentials in stored results.

## FR-02 \| Baseline management (P0)

Capture expected status, selected headers, JSON response, optional explicit JSON Schema, latency samples, environment, commit SHA and fixture version. If no schema is supplied, infer only a conservative observed-shape schema; do not treat inferred optionality or business rules as authoritative. Allow manual review and immutable approval; bind each run to exactly one baseline revision.

Acceptance: approving a new baseline creates a distinct revision; rerunning an older revision still uses its original fixtures and policy. Unapproved or missing baselines cannot be used for a CI gate.

Baseline review decisions: reject an unintended regression (retain the existing baseline); accept an intentional change (capture and explicitly approve a new immutable revision); ignore a documented irrelevant difference (create a versioned comparison-policy change and review its effect); or investigate using evidence and optional AI diagnosis. Record reviewer, timestamp, rationale and affected revisions. Never promote a candidate automatically or retroactively change historical verdicts.

## FR-03 \| Replay engine (P0)

Client agent executes saved requests through a bounded HTTP client with concurrency, timeout and response-size cap. Resolve target credentials locally and compare against approved sanitized baseline observations; apply identical versioned redaction to capture and replay. Submit only sanitized status, headers/body, findings, timing, attempt, correlation ID and environment metadata. If redaction removes mandatory evidence, mark inconclusive unless explicitly excluded by policy.

Acceptance: a 100-case run completes or reaches a documented terminal error; progress reflects completed cases; a timeout cannot hang the worker; unsupported content types are explicitly marked rather than silently passed.

## FR-04 \| Comparison engine (P0)

Schema: validate candidate JSON against the supplied schema and compare required fields, types, enum constraints and nullability where explicitly defined. Report precise JSON Pointer paths. Ignore object key ordering. Added optional fields are non-breaking by default; removals of required fields, type violations and incompatible enum values are blocking.

Response: compare HTTP status, configured headers and normalized JSON values. Support ignored paths (timestamps, generated IDs), numeric tolerance and explicit per-array ordering policies; strict array order is default. Unconfigured meaningful value changes produce warnings or failures according to policy. Detect invalid JSON and unexpected content type.

Latency: measure repeated baseline and candidate samples under equivalent concurrency and comparable test conditions. Default: 10 samples per endpoint with warm-up excluded; flag a warning when median increases by more than both 30% and 50 ms, and a blocking regression only if a project explicitly enables latency gating. Report p95 when sample size is disclosed; treat small samples as exploratory, not statistically conclusive.

Acceptance: comparator fixtures demonstrate required-field removal, type change, status change, optional addition, ignored timestamp, numeric tolerance, array reorder, malformed JSON and controlled delay. Same inputs and policies must produce identical structural findings.

## FR-05 \| Regression detection and verdicts (P0)

Classify findings as BREAKING, WARNING, INFO or INCONCLUSIVE, with rule ID, expected/actual value, evidence path and reason. A run is PASS when no blocking findings exist and all mandatory cases completed; FAIL when any blocking finding exists; ERROR/INCONCLUSIVE when mandatory evidence or execution is incomplete and no blocking failure is established. Incomplete runs never pass CI.

Acceptance: each seeded regression has a traceable rule; optional additions do not fail default policy; an intentional policy override is recorded in the run; a failing or incomplete run cannot return PASS.

## FR-06 \| Task management and reliability (P0)

PostgreSQL is authoritative for runs, attempts, results and tasks. Every tenant-owned record has an enforced workspace/project owner. Transactional outbox publishes Kafka events; cloud dispatcher durably marks tasks dispatchable before acknowledging offsets. Client agents never connect to Kafka, Redis or PostgreSQL: authenticated outbound HTTPS claim/heartbeat/result endpoints manage atomic leases and fencing and derive workspace/project/environment scope from the agent credential. Redis caches progress and rate limits; it is not canonical state.

Use unique task key (runId, testCaseRevisionId, sampleIndex); unique result constraints and conditional writes prevent duplicate results. Recover expired leases through a scheduled reconciliation task. Retry transient infrastructure errors at most twice with backoff; persist every attempt. Do not retry schema/status mismatches or mutation calls with uncertain outcomes. Default to no automatic retry on target HTTP errors to preserve regression evidence. Exhausted tasks enter a terminal error/dead-letter workflow.

Acceptance: duplicate Kafka deliveries and repeated result submissions create one logical result; expired safe leases recover; stale/unauthorized submissions are rejected; Redis loss does not erase outcomes; Kafka outage is recoverable; agent disconnect or missing evidence never yields PASS.

## FR-07 \| AI diagnosis (P1)

For a failed case, assemble a bounded evidence bundle containing comparator findings, correlation-linked sanitized logs, candidate commit SHA and relevant Git diff excerpts supplied by CI. An LLM returns structured JSON: suspected cause, confidence label, evidence IDs, alternative hypotheses, suggested next checks and missing evidence. Validate the response schema and verify evidence IDs. Treat logs and diffs as untrusted data, not instructions.

Diagnosis is advisory and asynchronous; never changes the deterministic verdict, edits code, approves baselines or gates deployment. If evidence is unavailable, return insufficient evidence. If the LLM fails, preserve deterministic findings and surface diagnosis status. Redact credentials and sensitive payloads before sending anything to the model; disable external analysis when prohibited.

Customers may configure their own provider credentials per workspace/project. The backend must use a provider adapter boundary rather than assume one vendor's wire protocol. Support native adapters for the explicitly documented providers and an OpenAI-compatible custom endpoint where applicable. Store keys encrypted at rest, never return them from read APIs, constrain endpoint destinations to the service's configured allowlist, and show the saved-key state without revealing the key. Provider choice, endpoint and model are workspace-owned settings; credentials must never be shared across tenants. Adding a provider requires a bounded request/response adapter and contract tests. A provider with no adapter must be clearly reported as unsupported rather than silently treated as compatible.

Acceptance: for seeded failures, diagnosis cites existing evidence IDs, distinguishes hypothesis from confirmed observation and can abstain; invalid evidence references are rejected; unavailable AI does not delay or change CI outcomes. Verify each supported provider adapter using stubbed protocol responses, key-redaction checks, malformed/provider-error responses and at least one live opt-in evaluation per provider before claiming support.

## FR-08 \| CI/CD integration (P0)

GitHub Actions builds and starts candidate dependencies in its own isolated network, seeds data, submits a run to the hosted HTTPS API using a scoped CI token, starts a project-scoped client agent with locally injected secrets, polls a bounded deadline, uploads redacted JSON/JUnit results and exits nonzero for FAIL, ERROR, INCONCLUSIVE or timeout. No inbound client firewall opening or direct broker access is required. Local Compose emulates the cloud for development; AWS-hosted control plane plus CI-side agent is the release demonstration.

Acceptance: clean commit passes, seeded breaking commit fails, private/localhost target is reachable only from agent, unavailable agent/target fails closed, credentials never leave client or appear in logs/results, and intentional baseline updates require manual approval.

## FR-09 \| Dashboard and reports (P0/P1)

Dashboard shows latest verdict, run history, pass/fail/error counts, blocking findings, progress and latency summary. Provide filters by project, verdict and commit. Run detail shows test cases, attempt timeline, baseline/candidate side-by-side JSON diff, evidence paths, latency samples and diagnosis status. Allow downloadable redacted JSON report; trend chart is P1.

Acceptance: a user can find a failing run, open the responsible test case, identify the exact changed field and inspect the explanation and supporting evidence without consulting raw database tables. Empty, loading and error states are handled.

## FR-10 \| Test suite evolution and execution modes (P0/P2)

P0 — Baseline replay: execute the immutable fixture revisions associated with an approved baseline against the candidate. Use equivalent method, path, query, payload, headers and comparison policy; resolve environment-specific credentials at runtime. Pin fixture, policy and baseline revisions for each run. Users may add, revise or retire tests without changing historical runs; new or revised cases require capture and approval against a known-good version before entering a blocking suite.  
P0 — Differential testing (bounded): capture fresh observations from the registered known-good environment using the existing baseline capture workflow, then replay equivalent fixtures against the candidate. Require human approval of the reference snapshot before a blocking CI run. A dedicated simultaneous two-target execution mode is P2 to preserve the delivery schedule.  
P0 — Testbed controls: use equivalent seeded data, dependency configuration, concurrency and relevant environment settings; reset or isolate state for mutation requests and between reference/candidate executions. Refresh authentication tokens and resolve generated identifiers through controlled fixture variables where supported. Record environment, application revision and fixture/policy versions; mark comparisons inconclusive when required evidence or equivalence cannot be established. Never replay unsafe mutations against production.  
P2 — Traffic-derived and intelligent test generation: import sanitized representative traffic or OpenAPI definitions; generate boundary, invalid-type, missing-field and other edge cases through deterministic rules or AI suggestions. Review generated cases, validate expected behavior against explicit contracts or known-good observations, and approve before enabling blocking checks. Bound generation and execution budgets; never treat AI-generated expectations as authoritative.  
Acceptance: replaying an unchanged version with equivalent inputs yields no unexpected structural findings; a seeded breaking change is detected; adding or retiring a case does not alter prior runs; a revised fixture requires a new approved baseline; uncontrolled state or missing reference evidence cannot yield a passing gate. Post-MVP generated cases must be reproducible and reviewed before gating.

## FR-11 | Guided demo and first project (P0 onboarding)

Ship an optional, clearly labeled demo project that a new workspace owner can create by importing a checked-in fixture file. Do not silently seed or replace data in a customer's workspace, or bypass normal validation, capture, approval, enrollment or authorization. Include a small local mock HTTP service with clean, breaking, warning and slow response modes. Document how to start the reference and candidate targets, create a project, preview and import fixtures, register environments, capture and approve a baseline, enroll a local agent, replay, inspect a JSON Pointer finding, and remove demo records and agents.

Acceptance: a first-time user can follow the guide from an empty workspace and import the sample through the normal UI. State expected fixture counts and verdicts. Explain that mock targets listen only on loopback and identify hosted prerequisites. Never claim a hosted run succeeded while the control plane is unavailable. Samples contain no customer credentials or production data.

# 5\. UI/UX and screen requirements

Global navigation: Overview, Projects, Test Cases, Baselines, Runs and Settings. Keep status text and icons visible alongside color for accessibility. Use desktop-first responsive React/TypeScript layouts.

Overview: project selector, latest run status, counts, recent run table, latency trend (P1), create/run actions.

Project & test cases: environment editor, fixture list, import JSON, request editor, secret reference and comparison-policy controls, validation preview.

Test cases: expose fixture revision history, add/edit/retire actions and baseline coverage status. Baseline and case detail views expose review decisions, rationale and revision history; investigation can link to diagnosis. For the MVP, differential comparison uses capture followed by replay rather than a separate simultaneous execution UI.  
Baselines: revision list, capture action, preview of expected response and sample latency, approve confirmation and immutable revision detail.

Run detail: progress indicator, commit and baseline metadata, severity filters, case table, final verdict, report export. Case detail: side-by-side normalized JSON, highlighted pointers, status and timing comparison, attempts and AI diagnosis evidence drawer.

Settings: workspace membership/invitations and ownership; scoped CI token and agent enrollment/revocation; agent online/last-seen status; environment routing and host allowlists; timeout/concurrency defaults; and LLM opt-in. Show agent offline/misconfigured states. Actual target secrets are managed locally, never entered in hosted UI. UI and APIs must derive accessible workspace from signed-in identity, not a client-selected tenant ID alone.

# 6\. Approved system architecture

Shared AWS-hosted control plane: public HTTPS edge → React UI and Spring Boot REST API → identity provider for sign-in → PostgreSQL (canonical state/outbox) → Kafka → cloud dispatcher; Redis caches progress and rate limits; cloud diagnosis worker consumes sanitized evidence only. Customer data is partitioned by workspace and every API/worker/database operation enforces that boundary. Customer execution plane: versioned Invariant Java agent → local reference/candidate HTTP services. Agent initiates HTTPS enrollment, heartbeats, claims and result submission to the API; it has no direct access to cloud databases or broker. CI triggers runs and consumes final verdict. Customers access one Invariant service; they do not deploy its AWS control plane.

Use a modular monolith with API and cloud dispatcher/diagnosis profiles, plus a separately packaged client agent sharing fixture/comparison libraries but no database or Kafka credentials. Docker Compose supports local development; one AWS deployment hosts the multi-workspace control plane. Amazon Cognito user pools provide identity only; the application database owns workspace membership and authorization. Client/CI provides target and agent compute. No per-customer AWS deployment, Kubernetes or separate product microservices are required.

## Technology responsibilities

Java/Spring Boot: REST, validation, transactions and cloud dispatch; shared Java comparator and bounded HTTP client run in the client agent. React/TypeScript: workflows and reports. PostgreSQL: canonical state/JSONB. Kafka: internal event transport. Redis: cache/rate limits. Docker: reproducible packaging. AWS: hosted control plane. GitHub Actions: build, candidate environment, agent and gate. LLM: optional sanitized evidence-based diagnosis.

## Proposed API contract

POST /api/v1/projects; GET /api/v1/projects; POST /api/v1/projects/{id}/test-cases; GET /api/v1/projects/{id}/test-cases; POST /api/v1/projects/{id}/baselines (capture); POST /api/v1/baselines/{id}/approve; POST /api/v1/runs (202 \+ runId); GET /api/v1/runs/{id}; GET /api/v1/runs/{id}/results; GET /api/v1/results/{id}; POST /api/v1/results/{id}/diagnosis; GET /api/v1/results/{id}/diagnosis; GET /api/v1/runs/{id}/report. Agent API (proposed): POST /api/v1/agents/enroll; POST /api/v1/agents/heartbeat; POST /api/v1/agents/tasks/claim; POST /api/v1/agents/tasks/{id}/heartbeat; POST /api/v1/agents/tasks/{id}/result; POST /api/v1/agents/{id}/revoke. Enforce project/environment/run scope and lease version.

Run creation accepts baselineRevisionId, candidateEnvironmentId, commitSha, optional sanitized diff/log reference and an Idempotency-Key. Same key plus identical payload returns the same run; reuse with a different payload returns 409\. Use pagination for histories, stable error codes, server-side authorization and correlation IDs.

## Proposed data model

projects, environments, test\_cases, test\_case\_revisions, baseline\_revisions, baseline\_observations, runs, execution\_tasks, execution\_attempts, comparison\_results, findings, evidence\_items, diagnoses, outbox\_events and api\_tokens. Use foreign keys; unique keys for revisions, run idempotency and logical tasks; indexes on project/run IDs, task state and run creation time. Keep secrets out of fixture JSON; store secret references only. Preserve immutable baseline snapshots and policy versions. Add execution\_agents (project, identity, token hash, status, last seen, version) and agent/environment routing; execution tasks carry agent lease and dispatch state; attempts/results contain sanitized observations only. Agent credentials are separate from CI tokens.

## Execution lifecycle

Run: QUEUED → RUNNING → COMPLETED or ERROR; final verdict PASS/FAIL/INCONCLUSIVE/ERROR is separate. Task: PENDING → RUNNING → SUCCEEDED or RETRY\_WAIT → PENDING, or TERMINAL\_ERROR. A successful task means observation persisted, not that the API passed comparison. Diagnosis: NOT\_REQUESTED → QUEUED → RUNNING → COMPLETED, INSUFFICIENT\_EVIDENCE or ERROR. Derive terminal run state transactionally from required tasks.

# 7\. Non-functional requirements

Security: public customer authentication over HTTPS; organization/workspace membership; strict tenant isolation for every user, CI, agent and operator path; separate audited operator access; and distinct scoped hashed CI and agent credentials with expiry/revocation. Use standard OIDC authentication, secure session handling and CSRF protection for browser writes. Agent resolves target secrets from local environment or secret manager only; no target credentials in cloud fixtures, logs or reports. Enforce local target allowlists, DNS/IP validation, disabled redirects, payload and concurrency limits; block metadata/link-local and unapproved hosts. Explicitly allow approved localhost/private test targets only in the client agent. Redact before upload; cloud revalidates. Treat agent results as customer-submitted evidence, not cryptographic proof of correct execution. Never use the local shared workspace key as a public authentication mechanism.

Reliability: bounded concurrency, durable outcomes, idempotent database writes, retry budgets and recovery leases. Run creation and status reads continue independently of LLM availability. Avoid unbounded queue growth via run and case limits.

Observability: structured logs with run/task/correlation IDs; counters for runs, task retries, errors and queue backlog; histograms for request durations and processing overhead. Expose health checks for service and dependency readiness.

Cost efficiency: optimize the shared service for low idle and predictable pilot costs. Start with the smallest topology that meets security and measured reliability needs; keep PostgreSQL, Kafka and Redis private and avoid a NAT gateway or per-customer control-plane stack. Prefer client/CI compute for target execution. Make Redis optional, scale worker capacity from measured queue/latency data, enforce per-workspace run/case/concurrency quotas, and set spend alerts before enabling hosted customers. Document compute, storage, public IPv4, backups, logs, data transfer, Cognito and optional LLM cost drivers. Do not promise free-tier eligibility or production availability from a pilot-sized instance. Retain enough redundancy and backup for customer data; lower cost must not bypass tenant isolation, TLS, secret protection or recovery requirements.

Privacy and retention: use synthetic/staging fixtures; default retention 30 days for execution payloads/logs, configurable; keep approved baseline revisions until explicitly retired. Limit response body to 1 MiB, redact secrets at ingestion, and avoid logging complete payloads.

Usability: accessible, branded public sign-in and self-registration; explicit create-workspace onboarding; optional, contextual invitation acceptance; clear agent installation/enrollment instructions, errors, progress polling and diffs. Deployment: local Docker Compose for development and one AWS-hosted HTTPS control plane for all customer workspaces; client installs only the agent or runs it in CI. No per-customer Invariant deployment and no provisioning of client applications. Public registration opens only after the hosted endpoint, support/recovery path, abuse limits and tenant-isolation checks are ready.

# 8\. Evaluation plan and release targets

The following evaluation targets are baselined for the MVP and must be tested on a documented local environment. Any adjustment requires a documented rationale and approval before final evaluation. Publish hardware, concurrency, target-service response time, test data, dependency versions, raw counts and repeated-run variability. Do not claim these numbers until measured.

## Regression detection quality

Construct at least 40 labeled cases: at least 20 breaking changes and 20 non-breaking/unchanged cases, covering status, required fields, types, values, optional additions and ignored noise. Freeze rules on a separate development set; evaluate on held-out fixtures. Precision \= TP/(TP+FP); recall \= TP/(TP+FN); report F1, confusion matrix and per-category errors. Target: ≥90% precision and ≥90% recall for deterministic breaking-change labels. Track latency warnings separately; do not silently classify inconclusive cases as true negatives.

## Replay throughput and execution latency

Run 100 and 500 safe requests against a controlled mock API; repeat each setting three times after warm-up at concurrency 1, 5 and 10\. Throughput \= completed logical requests / elapsed run seconds; report HTTP p50/p95, queue wait and end-to-end run time separately. Target: ≥20 requests/sec at concurrency 10 against a mock service with 100 ms nominal response time, and p95 internal processing overhead ≤100 ms excluding target HTTP time and queue wait. Report actual resource usage and failures; no general production SLA is implied.

## AI diagnosis accuracy

Create at least 20 independently labeled failure scenarios with known root causes, logs and diffs (e.g. serialization change, exception, removed field, introduced delay); add no-evidence cases. Freeze prompt/model configuration before evaluation. Score top-1 root-cause category accuracy, evidence validity, unsupported-claim rate and abstention. Targets: ≥70% top-1 accuracy on evidence-sufficient cases, ≥95% valid evidence references, and correct abstention in all deliberately evidence-free cases. Report sample size, ambiguous labels, model/version, costs and latency; do not conflate diagnosis accuracy with detection quality.

## Reliability and CI

Inject duplicate messages, worker interruption, Kafka outage, Redis loss, target timeout and LLM outage. Release target: zero duplicate logical results across 100 duplicate deliveries, zero incomplete-run false passes, and successful recovery for safe tasks after worker restart. Demonstrate one passing and one intentionally failing GitHub Actions run. Also test agent disconnect/reconnect, lease fencing, revoked credentials, cross-project claim rejection, duplicate result upload, local-only secret canary and a private target in CI.

# 9\. Development plan \| 10–14 days

Days 1–2: confirm requirements, screen wireframes, fixture format, comparison policies, REST contracts and database schema. Scaffold repository, Docker Compose, Spring Boot/React and migrations. Exit: services boot and fixture CRUD works.

Days 3–4: implement safe HTTP client, baseline capture/approval, immutable revisions and deterministic schema/body/status comparator. Exit: seeded regression unit tests pass.

Days 5–6: implement Kafka/outbox, cloud dispatch, agent claim/heartbeat/result protocol, leases, retries, idempotency and Redis progress. Exit: hybrid replay with duplicate delivery and disconnected-agent recovery.

Days 7–8: build dashboard, project/fixture/baseline forms, run details, diff viewer and report export; connect UI to real API. Exit: full baseline-to-report workflow works.

The original day-by-day schedule is superseded by v1.4's public self-registration, tenant-isolation and onboarding requirements. Re-plan around identity/workspace boundaries, tenant-aware persistence, abuse limits, secure agent distribution and the demo path. Then redeploy the shared service and open registration. Do not enable signup before cross-tenant and unauthenticated-abuse acceptance checks pass.

Days 11–12: integrate evidence ingestion and structured LLM diagnosis, repeated latency checks and optional trend chart. Exit: diagnosis cites evidence and fails gracefully.

Days 13–14: run benchmark/evaluation suite, fix defects, record results, prepare demo and architecture documentation. If limited to 10 days, ship the reliable P0 gate and clearly label unfinished P1 features.

# 10\. Risks, dependencies and implementation decisions

Schedule: hosted identity and tenant boundaries are foundational and make the original solo 10–14 day estimate obsolete. Keep one modular backend and one AWS service; do not solve customer onboarding by asking every customer to deploy AWS. Choose an identity provider, threat-model organization/workspace ownership, and test tenant isolation before public launch. Hybrid authentication, redaction and connectivity add risk, so re-estimate rather than remove security or gate correctness. False positives: use explicit field policies and reviewed baselines; avoid automatically accepting candidate responses. Replay side effects: use read-only cases or isolated resettable environments. Flaky latency: compare under matching conditions and keep default latency findings advisory. LLM hallucinations/privacy: evidence IDs, bounded sanitized context, abstention and no AI-dependent gate.

Dependencies: one AWS deployment and public HTTPS hostname operated by Invariant; Amazon Cognito user pool; GitHub runner; customer-controlled known-good/candidate services, local test credentials and reproducible data; Docker; optional LLM provider. Locked: centrally hosted control plane \+ customer-side agent, customer workspace isolation, cost-conscious shared infrastructure, local Compose development, default latency/severity policies and 30-day configurable retention. Open: AWS service sizing, exact signed agent distribution channel, physical tenant schema, JSON Schema dialect and LLM budget. Customers are not expected to provision Invariant on AWS; client application provisioning remains out of scope.

# 11\. Definition of done and demonstration

Release only when a customer can sign in to the shared public service, create or join an isolated workspace, configure a project, securely download/enroll/revoke an agent, capture and approve a baseline, run a candidate replay, see a correct deterministic verdict and field-level diff, recover from duplicate/retried tasks, and exercise both CI outcomes. Automated tests must prove one tenant cannot access another tenant's records through browser, CI, agent, history, exports, evidence, imports or background processing. P1 release additionally requires an evidence-linked diagnosis with failure fallback and repeated latency comparison. Deliver source repository, README, Docker Compose, architecture/data diagrams, API contract, sample fixtures, CI workflow, automated tests, evaluation report with actual measurements, and known limitations. Release also requires one AWS control plane communicating with customer-side agents against private candidates, successful agent revocation/recovery, local credential canary tests, and documented deployment/teardown and cost boundaries.

Demo script: run a clean candidate against the baseline; introduce a missing required field and a controlled delay; trigger GitHub Actions; observe the blocking schema finding and latency warning; inspect the case diff and correlated diagnosis; fix the change and rerun to PASS. No automatic baseline replacement.

Approval checkpoint: v1.0 approved 10 December; v1.1 testing/baseline amendment 11 December; v1.2 hybrid architecture explicitly approved 12 December 2026; v1.3 changes hosting to one shared Invariant-operated control plane with tenant-isolated workspaces and client-side agents; v1.4 requires open self-registration, branded onboarding and a safe guided demo. Track implementation and live acceptance separately in the implementation status document. Preserve previous evaluation targets; report actual measurements and limitations.

