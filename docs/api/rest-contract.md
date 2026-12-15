# Invariant REST contract

## Availability in the local implementation

The API uses `/api/v1`. Health is exposed at `/actuator/health`. Start the backend with the `local-workspace` profile for `POST /api/v1/local-session` and then send its session cookie and `X-CSRF-Token` on member writes. That profile authenticates one development workspace member. With dispatch disabled, the local test harness can use `POST /api/v1/local-execution/runs/{runId}/claim` and `POST /api/v1/local-execution/runs/{runId}/tasks/{taskId}/result`. Enable dispatch for agent enrollment, routing writes and the HTTPS bearer protocol. The project agent inventory reads are available through `ExecutionController`.

Configuration, import, baseline, review, replay, run/result history and reports are implemented locally. CI credentials are issued by workspace members and restrict replay submission, run/report reads and run-scoped agent bootstrap and revocation. Supporting evidence uploads, diagnosis and diagnostic evidence links remain prospective. Ordinary evidence expiry is enforced on reads. Physical purge is pending. See the [runtime route inventory](../study/runbook.md#api-route-map) and [verification status](../implementation-status.md).

This design contract follows PRD v1.2 (FR-01–10), ADD v1.1 (§§4–9, 11–14), and the UI/UX freeze. This draft defines the proposed wire interface and operational defaults. [PRD](../Invariant%20%E2%80%94%20Product%20Requirements%20Document%20%28MVP%29.md) · [ADD](../Invariant%20%E2%80%94%20Architecture%20Design%20Document%20%28ADD%20v1.0%29.md) · [UI/UX freeze](../../design/stitch_invariant_api_platform_ui/UI-UX-Freeze.md)

[OpenAPI draft](openapi.json) · [Agent protocol](agent-contract.md) · [State transitions](../contracts/state-transitions.md) · [Redaction rules](../contracts/redaction-rules.md)

## Common rules

- All paths below are relative to `/api/v1` on the HTTPS control plane. JSON uses UTF-8 and camelCase. IDs are opaque, timestamps are UTC RFC 3339 strings, commit SHAs are full 40- or 64-digit Git hashes, and durations use the unit in the field name. Unknown write properties and duplicate JSON keys are rejected. Clients tolerate additive response fields.
- A browser uses a same-origin authenticated session with an HttpOnly, SameSite cookie and CSRF header on writes. The local-workspace profile disables the Secure flag for loopback HTTP. The EC2 pilot keeps the local member UI on a loopback listener reached by an authenticated Systems Manager tunnel. The public edge exposes only the machine protocol and health. Hosted browser identity remains a separate deployment option. Workspace members can operate the MVP UI. IdP and session bootstrap are deployment decisions. A project CI bearer token has explicit `runs:submit`, `runs:read`, and/or `agents:bootstrap` scopes. Bootstrap and reads are restricted to runs submitted by the CI identity. CI has no configuration or baseline approval privileges. Agent and enrollment credentials have their own endpoints and are never interchangeable with CI tokens. Persist only credential hashes. Display issued secrets once and send credential responses with `Cache-Control: no-store`.
- Every request receives an opaque `X-Correlation-Id` response header. Errors return `{ "code": "VALIDATION_FAILED", "message": "Review the highlighted fields.", "correlationId": "...", "details": [{ "path": "/request/path", "code": "RELATIVE_PATH_REQUIRED" }] }`. Messages and details are safe to display. Use 400 for malformed JSON or cursors, 401 for invalid credentials, 403 for wrong credential type or missing scope, 404 for resources outside the caller’s visible scope, 409 for state conflicts, 412 for stale preconditions, 413 for oversized submissions, 415 for unsupported request media, 422 for invalid fields or semantic input, 428 for missing required preconditions, 429 for rate limits and 503 for temporary unavailability. A 429 includes `Retry-After`. An HTTP target error is recorded in evidence and never returned as the API HTTP status.
- List responses use `{ "items": [], "nextCursor": null }`. `limit` defaults to 25 and caps at 100. Opaque cursors are bound to caller scope, resource and filters. Histories sort by immutable `createdAt DESC, id DESC`, with the first page establishing a high-water mark so subsequent inserts do not shift the traversal. Changing filters restarts pagination. An empty result is 200.
- Versioned edits and state changes marked below take `If-Match` with the current strong ETag returned by the detail read. Stale writes return `412 STALE_RESOURCE`. A successful edit returns the updated resource and ETag.
- Operations marked **key** require an `Idempotency-Key` header (8–128 ASCII letters, digits, dots, underscores or hyphens). Scope is authenticated principal, project, and method/route including the addressed resource. Compare the canonical validated JSON request including accepted defaults. A matching retry returns the original status and identifiers. A different payload returns `409 IDEMPOTENCY_CONFLICT`. Resolve a matching retry after current authorization and before mutable preconditions, so an accepted retry can recover after its original precondition changes. Creation and its receipt commit together. Execution submission receipts survive payload retention with the run record. Credential issuance and exchange have separate recovery rules.

| Status | Stable codes clients may branch on |
| --- | --- |
| 400 / 422 | `MALFORMED_REQUEST`, `INVALID_CURSOR` / `VALIDATION_FAILED` |
| 401 / 403 / 404 | `INVALID_CREDENTIAL` / `FORBIDDEN` / `RESOURCE_NOT_FOUND` |
| 409 | `IDEMPOTENCY_CONFLICT`, `IMPORT_PREVIEW_STALE`, `BASELINE_NOT_APPROVABLE`, `BASELINE_UNAVAILABLE`, `ENVIRONMENT_ALIAS_CONFLICT`, `ENVIRONMENT_INELIGIBLE`, `RUN_NOT_TERMINAL`, `RUN_CLOSED`, `DIAGNOSIS_UNAVAILABLE`, `AGENT_PROTOCOL_UNSUPPORTED`, `STALE_LEASE`, `RESULT_CONFLICT` |
| 412 / 428 | `STALE_RESOURCE` / `PRECONDITION_REQUIRED` |
| 413 / 415 / 429 / 503 | `PAYLOAD_TOO_LARGE` / `UNSUPPORTED_MEDIA_TYPE` / `RATE_LIMITED` / `SERVICE_UNAVAILABLE` |

## Project, environment and credential management

Browser session required unless indicated.

| Method and path | Contract |
| --- | --- |
| GET /projects · GET /projects/{projectId} | List or read projects with fixture count, latest verdict and current approved baseline ID when present. |
| POST /projects · PATCH /projects/{projectId} | Create (201) or edit (200, ETag) name, description and project settings. |
| GET /projects/{projectId}/overview | Latest replay, verdict counts, blocking finding count, progress and latency summary; recent runs use the run list. P1 trends use the filtered run history. |
| GET/POST /projects/{projectId}/environments | List or create (201) a versioned environment. |
| GET/PATCH/DELETE /environments/{environmentId} | Read, edit (ETag), or retire (ETag, 204) an environment. Retired environments are unavailable for new submissions. Existing execution metadata stays pinned. |
| GET /projects/{projectId}/agents · GET /agents/{agentId} | Agent state and last seen, protocol/build version, run scope and environment bindings. |
| POST /projects/{projectId}/agent-enrollments | Issue a one-time enrollment secret (201) for a named project agent with explicit environment bindings. |
| POST /runs/{runId}/agent-enrollments | Issue a one-time enrollment secret (201) for this replay and its pinned candidate environment. Browser or owning CI identity with `agents:bootstrap`. |
| GET/PUT /agents/{agentId}/environments | Read or replace persistent agent bindings (ETag). Replacing bindings fences removed bindings immediately. |
| POST /agents/{agentId}/revoke | Revoke agent access (204, repeatable). An owning CI identity with `agents:bootstrap` may revoke its run-scoped agent. |
| GET/POST /projects/{projectId}/ci-tokens | List token metadata or issue a scoped, expiring token (201). A replacement issued with `replacesTokenId` inherits the same CI identity. Revoke the old token after updating the CI secret. |
| POST /ci-tokens/{tokenId}/revoke | Revoke CI token (204, repeatable). |

A project settings response exposes editable settings and the names of deployment-managed fields. Environments carry a project-unique alias, role (`KNOWN_GOOD` or `CANDIDATE`), optional nonsecret base URL, allowlisted hosts and local secret reference names. Project configuration supplies execution limits and the redaction policy revision reference. Environment configuration may narrow timeout and concurrency. Default method is GET, the response body cap is 1 MiB, redirects are disabled, and mutations require explicit project opt-in plus testbed isolation/reset evidence. Managed settings apply only to new scheduling unless an authorization change requires fencing existing leases.

Configuration PATCH accepts partial updates. Omitted fields retain their current values. An explicit null clears only a nullable setting. When creating a project, save its initial environment aliases and allowlists through the environment routes before capture or replay.

Project creation initializes the first redaction policy revision. Project updates can select a revision owned by that project. The current backend marks latency gating and diagnosis as managed until those features are available. Environment aliases are unique within a project after trimming and case normalization. Allowlist entries are hostnames or IP literals. Optional base URLs use HTTP(S), match an allowlisted host, and exclude user info, query and fragment. An environment edit appends a revision. Retirement updates eligibility and the ETag while preserving the latest revision and its read and list visibility.

## Fixtures and import

| Method and path | Contract |
| --- | --- |
| GET/POST /projects/{projectId}/test-cases | List or create (201, **key**) a fixture and first revision. List supports `q` (name or path), `method`, `validation` and `status`. |
| POST /projects/{projectId}/test-cases/validate | Validate the same input used to create a revision. Returns field issues or the normalized candidate revision, with 200 for a well-formed request. |
| GET /test-cases/{testCaseId} | Fixture metadata, current revision, validation and approved baseline coverage. |
| GET/POST /test-cases/{testCaseId}/revisions | Read revision history or append an immutable revision (201, ETag, **key**). |
| GET /test-cases/{testCaseId}/revisions/{revisionId} | Read a pinned revision. |
| POST /test-cases/{testCaseId}/retire | Retire (ETag, 204). Future captures omit it, and approved revisions keep their original suite. |
| POST /projects/{projectId}/test-cases/imports/preview | Validate an array of Invariant fixture inputs. Returns preview ID, expiry, counts and row dispositions `READY`, `INVALID` or `DUPLICATE`. |
| POST /projects/{projectId}/test-cases/imports/{previewId}/commit | Commit the shown READY rows atomically (201, **key**). Duplicate and invalid rows are skipped. A stale preview returns `409 IMPORT_PREVIEW_STALE` with no partial import. |

The fixture wire shape carries a name, request, optional explicit JSON Schema and comparison policy. Paths are origin-relative and query is a list of name/value pairs so repeated keys survive. The [fixture and policy formats](../formats/README.md) define defaults, validation, pointer behavior and redaction. List and detail reflect whether the current revision is eligible under the project's mutation and header-redaction settings. Names are reserved per project using trimmed, case-folded keys, including for retired fixtures. Write conflicts use `FIXTURE_NAME_CONFLICT` for a duplicate name and `FIXTURE_RETIRED` for a new edit to a retired fixture. An exact write retry returns the original revision and ETag, including after retirement.

Import previews are principal/project-bound, accept 1–100 rows, expire after 15 minutes, and detect duplicates by project-local normalized name (trimmed and case-folded), including earlier valid rows in the same preview. Preview row indexes are zero-based. Confirmation sends the preview ID and idempotency key without a request body. Commit requires at least one ready row and revalidates the ready rows against current configuration and uniqueness in the same transaction. After success the preview is consumed, with exact retries recoverable through the original key even if the preview has expired or been cleaned up.

## Capture, review and replay

| Method and path | Contract |
| --- | --- |
| GET/POST /projects/{projectId}/baselines | List baseline records or schedule a capture (202, **key**) using `environmentId`, `commitSha` and testbed metadata. Returns `baselineId` and `runId`. |
| GET /baselines/{baselineId} | Draft or approved baseline with approval state, capture run, reference metadata, case count, evidence completeness, previous revision ID and ETag. |
| GET /baselines/{baselineId}/results · GET /baselines/{baselineId}/results/{resultId} · GET /baselines/{baselineId}/fixtures/{testCaseId}/result | Paginated baseline cases and case details by result or fixture ID. Approved snapshots remain available through these routes when ordinary capture evidence expires. |
| POST /baselines/{baselineId}/approve | Explicit human approval (200, ETag, **key**) with unique `name`, `rationale`, and `confirmed: true`. |
| POST /baselines/{baselineId}/retire | Retire an approved revision (204, ETag). Existing runs and their snapshot references are preserved. |
| GET/POST /baselines/{baselineId}/reviews · GET/POST /results/{resultId}/reviews | List or append audit decisions (201, **key**). Input is disposition, rationale and optional finding ID on a result. |
| GET /runs | History filters `projectId`, `mode`, `status`, `verdict` and `commitSha`. |
| POST /projects/{projectId}/run-evidence | P1. Register a bounded sanitized log or diff excerpt (201, **key**) with its candidate commit SHA. Browser or CI with `runs:submit`. Returns an evidence ID for a subsequent submission. |
| POST /runs | Schedule replay (202, **key**) with `baselineRevisionId`, `candidateEnvironmentId`, `commitSha`, testbed metadata, and optional sanitized `evidenceRefs`. Browser or CI with `runs:submit`. |
| GET /runs/{runId} | Canonical polling view. Browser or owning CI identity with `runs:read`. |
| GET /runs/{runId}/results · GET /results/{resultId} | Case list and evidence detail, including attempts and findings. List filters by `severity`. Browser session. |
| GET /runs/{runId}/report | Browser or owning CI identity with `runs:read`. `format=json\|junit` selects redacted JSON or JUnit-compatible XML. Returns `409 RUN_NOT_TERMINAL` until terminal. |
| GET/POST /results/{resultId}/diagnosis · GET /results/{resultId}/evidence/{evidenceId} | P1. Read diagnosis, request/retry (202, **key**) an advisory diagnosis for a failed case, or read a verified sanitized evidence excerpt. Browser session. |

Capture pins all active validated fixture revisions and their policies against a registered known-good environment. Require at least one mandatory case and a known-good commit. Persist a linked draft, execution, tasks and outbox rows atomically. Approval checks complete mandatory evidence and current draft version, records authenticated reviewer/time/rationale, freezes the snapshot, and makes the draft ID usable as the `baselineRevisionId`. Drafts with failed or missing required evidence return `409 BASELINE_NOT_APPROVABLE`. A concurrent approval or retirement can win only once. The project's current approved baseline is the latest nonretired approval. CI continues to name a specific baseline.

Review dispositions are `REJECT_UNINTENDED_REGRESSION`, `ACCEPT_INTENTIONAL_CHANGE`, `IGNORE_DOCUMENTED_DIFFERENCE` and `INVESTIGATE`. The service records reviewer, timestamp, rationale and affected revision IDs derived from the subject. A disposition records audit intent. An intentional change requires the separate approval operation, and an ignored difference requires a new policy revision and capture before gating.

Replay validates that the baseline is approved and available and that the candidate is registered to the same project. It pins the baseline's entire suite, fixture/comparison/redaction revisions and settings, candidate configuration version, testbed context, and task plan. No fixture subset is accepted. Testbed metadata carries safe seed/dependency/settings version IDs, execution concurrency and isolation/reset confirmation as applicable. An absent or unverified prerequisite is visible in evidence and can prevent PASS. P1 evidence references identify previously sanitized uploads with the same project and commit, visible to the caller. The control plane validates the content before persistence. Capture and replay can queue for offline or yet-to-bootstrap agents until the server deadline. A state conflict such as a retired baseline or ineligible environment returns 409 and a cross-project reference returns 404.

The 202 response carries `runId` and an initial polling URL via `Location`. For capture, it also carries `baselineId`. Use the polling resource for subsequent state. Browser and CI may start with a two-second polling interval, respect `Retry-After` and stop at the deadline. CI starts and seeds the candidate before submission, starts the run-scoped agent after submission, and uploads the terminal redacted report when available. Only a terminal PASS allows release. Polling timeout, API unavailability and all other terminal verdicts block release.

### Local capture and replay

With the loopback `local-workspace` profile and Kafka dispatch disabled, a signed-in operator can use `POST /local-execution/runs/{runId}/claim` to obtain one `ClaimedTaskView`. A 204 means there is no available claim. Pass the claim to the [local agent](agent-contract.md#local-functional-runner) with its private target mapping, then submit the resulting `ResultWrite` to `POST /local-execution/runs/{runId}/tasks/{taskId}/result` with the workspace session, CSRF token and an idempotency key. The runner occupies one local slot per run. A local claim expires after at most 60 seconds. Claim polling settles expired work without sending a replacement request. The local transport does not require Kafka or a hosted agent identity.

Capture review exposes declared testbed conditions on the baseline and actual observations, observed testbed conditions and evidence issues on case results. Approval requires a useful response for every mandatory case and matching safe version and concurrency evidence. Mutating cases additionally require recorded isolation and reset. Approved snapshots keep independent copies of the usable observations and their testbed evidence. Review decisions are history entries. They leave approval, policies and verdicts unchanged.

## Progress, evidence and retention

| Field | Meaning |
| --- | --- |
| `status` | `QUEUED` until the first claim, then `RUNNING`. Terminal `ERROR` if any mandatory task ends in terminal error, including at the deadline. Otherwise terminal `COMPLETED`. A pre-claim deadline may take a queued run directly to ERROR. |
| `verdict` | Null while active and throughout capture. For a terminal replay, choose FAIL if any blocker is established, otherwise ERROR for missing mandatory execution due to executor/configuration failure, otherwise INCONCLUSIVE for insufficient mandatory comparable evidence, otherwise PASS. A run with lifecycle ERROR may still have verdict FAIL. |
| `progress.cases` | Total and completed count distinct fixture cases. A case completes when all of its planned tasks settle. It counts as errored if any of those tasks terminates in error, and successful if all finish with durable observations. Comparison outcomes stay in the verdict and findings. |
| `progress.tasks` | Counts by logical task state. Retries add attempts and leave the task denominator fixed. A successful task records a durable observation that may contain findings. |
| `agents`, `reasonCode`, `deadlineAt` | Show participating agents, current or terminal execution reason and the server cutoff. |

Finalize the run after all planned work settles or when the deadline closes outstanding work. Optional cases cannot satisfy mandatory evidence requirements. Their established blocking findings still count. A deadline that closes only optional work does not itself change the verdict to ERROR.

Case detail exposes pinned revision IDs, the sanitized normalized reference and captured or candidate observations, exact JSON Pointer findings, schema source, HTTP metadata, timing and attempts with an execution, target or control-plane source, attempt number, lease version, attempt state, request certainty, duration, reason and correlation ID. Finding severities are `BREAKING`, `WARNING`, `INFO` and `INCONCLUSIVE`. An available case may carry an empty findings array. Evidence state is explicit (`AVAILABLE`, `MISSING`, `EXPIRED`) and expired data is omitted from reports. Preserve summary, stable finding pointers, attempts' non-payload metadata and canonical verdict after payload expiry. Keep approved reference evidence until explicitly retired. Retirement makes it eligible for collection only after protecting the pinned references required by retained or active runs. Default execution payload/log retention is 30 days. A report still exposes the verdict after expiry. A replay's JUnit-compatible output includes one case per fixture and a synthetic gate failure/error if required to reflect a non-PASS verdict that case entries have not represented.

P0 records timing per observation and exposes basic summaries. Repeated latency comparison and gating follow the implementation plan's proposed P1 interpretation pending review. P1 warns only if the median increase exceeds both 30% and 50 ms under comparable conditions, includes sample counts with any p95, and requires explicit opt-in to block. Diagnosis uses bounded sanitized evidence IDs and reports `NOT_REQUESTED`, `QUEUED`, `RUNNING`, `COMPLETED`, `INSUFFICIENT_EVIDENCE`, `ERROR` or presentation state `DISABLED`. Diagnosis has no effect on the gate.

## Review and acceptance

Confirm the proposed browser session model, CI ownership/lifetime, run deadline and concurrency defaults, retention details and the P0/P1 latency interpretation. Exercise exact and conflicting retries, concurrent approval and revision edits, stale imports, expired evidence, the four review decisions, and CI reads for every terminal verdict. The physical schema, comparator rules and redaction specification are companion drafts.
