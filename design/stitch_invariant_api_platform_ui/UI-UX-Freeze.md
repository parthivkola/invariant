# Invariant MVP UI/UX freeze

**Design baseline v1.2 · 12 December 2026; v1.3 amendment · 15 December 2026**

The [Invariant MVP PRD v1.4](../../docs/Invariant%20%E2%80%94%20Product%20Requirements%20Document%20%28MVP%29.md) governs current scope and acceptance. The [Invariant ADD](../../docs/Invariant%20%E2%80%94%20Architecture%20Design%20Document%20%28ADD%20v1.0%29.md) defines the execution model and frontend responsibilities; its detailed tenant diagrams need an update. This document and the [design system](invariant_design_system.md) define implementation behavior for the 18 existing product screen families. The exports show representative sample states at desktop, tablet and mobile widths. Public authentication/onboarding and the importable demo acceptance are requirements added below; the current export set does not yet show those screens. The replacement Sydney beta implements the hosted entry flow. Actions that require real persistence or execution are specified below.

## Public registration and first workspace (PRD v1.4 amendment)

Add a public entry page that uses the same Invariant logo, typography, color tokens, spacing, button styles, and error language as the authenticated product. Show **Create account** and **Sign in** as clear primary choices. The credential screens may be identity-provider hosted, but should be branded where supported and explain verification, password setup, and recovery. Return users to Invariant after the server-side OIDC flow.

After authentication, route by membership state. A user with no workspace sees **Create workspace** first. Show invitation acceptance only when following a valid invite link, or as a secondary **Have an invitation?** action; never make it look mandatory after every sign-in. Display distinct verified-email, expired-invite, empty-workspace, pending, and recoverable-error states. Preserve keyboard navigation, visible focus, and return focus when dialogs close at desktop, tablet, and mobile widths.

The checked-in Lamp Shop demo is optional and must be created through the normal project and fixture-import workflow. Do not silently seed a real workspace. See [demo/README.md](../../demo/README.md) for the intended user walkthrough and expected clean, warning, and breaking outcomes. The static exports predate these screens. The React application includes the entry and workspace invitation flows. Cognito visual acceptance requires a staging deployment.

## Screen validation

| Screen | PRD | Frozen behavior |
| --- | --- | --- |
| [01 Overview](01_overview_desktop_1440_1000/code.html) | FR-09, §5 | Project switcher scopes the latest verdict, progress, counts and recent runs. Include PASS, FAIL and ERROR counts, blocking findings and a latency summary. Open a listed run or its primary finding. Provide Create project and New replay. The trend is P1. |
| [02 Projects](02_projects_desktop_1440_1000/code.html) | FR-01 | List projects with fixture count, current approved revision if present, environments and latest verdict. Create opens an empty form. Configure opens the selected project. |
| [03 Project configuration](03_project_config_desktop_1440_1000/code.html) | FR-01, FR-03, §7 | Edit baseline and candidate environments, aliases, optional nonsecret URLs, agent bindings, per-environment secret reference names, allowlist, timeout and concurrency. Defaults are GET, redirects off and mutations disabled. Enabling mutations requires explicit isolation and reset confirmation. The P1 project setting controls whether latency can block. |
| [04 Test cases](04_test_cases_desktop_1440_1000/code.html) | FR-01, FR-10 | Search fixtures by name or relative path and filter by method and validation. Show revision history, validation and coverage in approved baselines. New, edit and import are available at every width. A duplicate opens an unsaved copy. Retiring a fixture removes it from future captures and preserves referenced revisions. |
| [05 Request editor](05_request_editor_desktop_1440_1000/code.html) | FR-01, FR-04, FR-10 | Edit name, method, relative path, query, headers, JSON body, optional explicit schema and comparison policy. Validate input before saving a revision. Use per-array JSON Pointer overrides, numeric tolerance, ignored paths, compared headers and meaningful-value severity. Latency gating lives in project configuration. |
| [06 Baselines](06_baselines_desktop_1440_1000/code.html) | FR-02, FR-10 | List capture progress and revision approval separately. Show the capture agent and its availability. Capture selects an approved baseline environment and known-good commit SHA. Review drafts and inspect approved revisions from the same list. |
| [07 Baseline review](07_baseline_review_desktop_1440_1000/code.html) | FR-02, FR-04, FR-10 | Identify the capture agent and redaction policy. Browse every captured fixture, status, selected headers, response JSON, schema source, sample timings and capture failures. Approved revisions open read-only. Continue to approval only when required evidence is complete. |
| [08 Run history](08_run_history_desktop_1440_1000/code.html) | FR-06, FR-09 | Filter by project, verdict and commit. Active executions open live detail. Terminal runs open results. Use stable pagination and preserve filters and page on back navigation. |
| [09 New replay](09_new_replay_desktop_1440_1000/code.html) | FR-02, FR-03, FR-06, FR-10 | Select a project, one approved revision and one registered candidate environment. Supply candidate commit SHA and optional sanitized log/diff references. Show candidate agent readiness, last heartbeat, pinned fixture count and policy. Accepted submissions open the live view using the returned run ID. |
| [10 Run details](10_run_details_desktop_1440_1000/code.html) | FR-03, FR-05, FR-09, FR-10 | Show assigned agent, disconnects, expired leases, run metadata, completed-case progress, terminal verdict, severity-filtered results and redacted JSON report. Replay again prefills the pinned revision and candidate settings for a new submission. |
| [11 Case detail](11_regression_analysis_desktop_1440_1000/code.html) | FR-02, FR-04, FR-05, FR-07, FR-09, FR-10 | Show normalized diff, findings, expected/actual values, exact JSON Pointers, HTTP metadata, attempt history and correlation ID. Open P1 latency and the diagnosis evidence drawer from the case. Record review decisions and display the audit history. |
| [12 Settings and CI/CD](12_settings_ci_cd_desktop_1440_1000/code.html) | FR-06, FR-07, FR-08, §7 | Enroll and revoke project agents, show health, last seen and environment bindings. Show scoped CI tokens, allowlist, timeout/concurrency defaults, retention, response cap and P1 diagnosis controls. Managed values are visibly read-only. Provide the GitHub Actions gate setup and result/export guidance. |
| [13 Live execution](13_live_execution_desktop_1440_1000/code.html) | FR-03, FR-06, FR-09 | Show the assigned agent and lease status. Poll by run ID and show completed cases, task states, retries and correlations. Keep progress and the verdict independent. Preserve the URL and selection when results arrive. |
| [14 Interface states](14_interface_states_desktop_1440_1000/code.html) | FR-03, FR-06, FR-09, §7 | Reference sheet for loading, first-use empty, target unreachable, queue interruption, agent failures, missing evidence and no filter matches. Use these states in context. |
| [15 JSON import](15_json_import_desktop_1440_1000/code.html) | FR-01, §2 | Accept Invariant fixture JSON, preview per-row validation and duplicate skips, and require a confirmation. Imported cases use the active project and become fixture revisions. |
| [16 Baseline approval](16_baseline_approval_desktop_1440_1000/code.html) | FR-02, FR-08 | Confirm the reviewed capture, name the immutable revision and acknowledge intentional changes. Approval makes the revision selectable. Existing CI configuration remains pinned until explicitly updated. |
| [17 Latency comparison](17_latency_comparison_desktop_1440_1000/code.html) | FR-04, FR-09 P1 | Show endpoint median deltas in ms and percent, p95 when sample count is disclosed, measured samples and comparison conditions. Show an inconclusive state for missing or incomparable measurements. |
| [18 Diagnosis evidence](18_ai_diagnosis_evidence_desktop_1440_1000/code.html) | FR-07, FR-09 P1 | Use as a standalone companion to the case drawer. Show advisory hypothesis, confidence label, alternative explanations, next checks and missing evidence with links to verified sanitized evidence IDs. |

## Final interaction flows

### Project, fixture and import

1. **Projects → Create project → Save → Project.** Require a project name, environment aliases and allowlisted hosts. Validate any supplied HTTP(S) URL. Allow local URL mapping and save before agent enrollment. Show inline errors for invalid or unauthorized targets, with safe messages and correlation IDs for server failures. Use references for secrets and reject literal credentials. On success return to project context and offer New test case and Import JSON.
2. **Test Cases → New or Edit → Validate → Save revision.** Reject unsupported methods, absolute paths, malformed JSON, invalid pointers and disallowed mutations. Validate JSON schema if supplied and label observed-shape inference in review. Validate on submission, focus the first invalid input and keep entered data after an error. Cancel/back with unsaved edits opens a discard confirmation.
3. **Import JSON → Choose file or paste → Validate → Preview → Import.** Show parsed, ready, duplicate and invalid counts and row-specific errors. Allow replacing the input. Skip duplicates and leave invalid rows out of the explicit ready count. Commit the displayed valid set and return to the refreshed case list with imported and skipped counts. Keep the preview on failure.

### Capture, review and approval

1. **Baselines → Capture baseline.** Choose the registered known-good environment and commit. Use current validated fixture revisions and policies. With zero usable cases, link to Test Cases. Show progress, failed observations and recovery for unavailable targets or interrupted capture.
2. **Capture completed → Review.** Select a fixture and inspect status, selected headers, JSON, schema source, timings and pinned revision. Label absent or unparsable data explicitly. An incomplete capture cannot advance to approval.
3. **Review → Approve → Confirm.** Show source environment and SHA, previous revision if applicable, proposed unique revision name, changed paths, required rationale and an unchecked positive confirmation. A first capture has no prior revision comparison. Submit once, handle stale approval by reloading the capture and return to the immutable revision after success. Historical runs retain original snapshots. CI selects the revision explicitly by ID. Record the authenticated reviewer, server timestamp, rationale and affected revisions.

### Review decisions and suite evolution

Open the review from baseline review or a case finding. Require a rationale, show the affected baseline, capture, fixture and policy revisions where available, and expose previous decisions with reviewer and timestamp. The four dispositions share the same audit presentation.

| Decision | Next action and effect |
| --- | --- |
| Reject unintended regression | Record the rejection and return to the existing approved baseline. The run verdict remains fixed. |
| Accept intentional change | Open a fresh known-good capture from a case finding, or continue to explicit approval from a complete reviewed capture. A separate approval action creates an immutable revision. |
| Ignore documented irrelevant difference | Open the policy editor in the affected fixture context. Preview the prospective effect on the finding, save a new revision, then capture and approve before it can gate CI. Existing results retain their original policy. |
| Investigate | Open the deterministic finding and evidence. Offer advisory diagnosis when enabled. Keep the baseline and verdict pinned. |

Show whether the latest fixture revision is covered by an approved baseline, awaiting capture or retired. The history lists prior revisions and the baselines that pin them. Retirement excludes the fixture from future captures. Previously approved revisions can still replay their original suite. Adding or revising a fixture takes effect for blocking runs only after capture and approval.

### Client agents and environment routing

1. **Settings → Client agents → Enroll agent.** Show the project, agent name and environment. After enrollment, show “Awaiting first heartbeat” until the agent connects over outbound HTTPS. Keep CI and agent credentials separate. Never prompt for a target secret.
2. **Project configuration → Agent routing.** Bind eligible project agents to baseline and candidate aliases. Show the allowlist and secret reference names. Map private URLs and resolve credentials on the client. Show the baseline agent at capture and the candidate agent at replay. A saved project can await setup.
3. **Settings → Revoke.** Name the agent and project, explain loss of task access and allow cancellation. After confirmation, refresh eligibility and bindings. Historical attempts retain their agent identity.
4. **Live execution → Run details.** Keep progress and verdict separate. Show the last heartbeat, assignment, retry reason and correlation ID. An offline agent, expired lease or missing required evidence cannot produce PASS. Show the canonical outcome from the API.

| Condition | Where to show it | Recovery |
| --- | --- | --- |
| No eligible agent | Capture and replay | Link to routing or enrollment. Allow a queued CI run to await agent startup within its deadline. |
| Offline or misconfigured | Settings and execution | Show last seen and check the local mapping or restart the agent. |
| Missing secret | Affected task | Identify the reference and direct the user to local configuration. |
| Lease expired | Attempt timeline | Show whether a safe retry is scheduled or execution ended. Never suggest retrying an uncertain mutation. |
| Redacted or missing evidence | Case and run details | Identify the affected pointer. Review policy or recapture a comparable baseline. Preserve the original verdict. |

### Replay and results

1. **Overview or Runs → New replay.** Offer approved revisions only. Changing project resets dependent environment and baseline selectors. If no approved baseline exists, disable Start replay and link to Baselines. Validate candidate, commit and optional sanitized references. Apply configured limits and show the pinned count without a fixture subset control.
2. **Start replay → Live run.** Disable duplicate submission while pending. Preserve the idempotency key on ambiguous retry with identical inputs. Surface a conflict or validation failure without dropping the form. Active runs have a queued/running state and pending verdict. Count distinct case outcomes once regardless of task retries. On polling failure keep last known progress and show a retry. On terminal state show results at the same run URL.
3. **Check testbed equivalence.** Capture and replay show the registered environments, application revisions, seeded data, dependency configuration, concurrency and relevant settings. Confirm reset or isolation for mutations and between reference and candidate execution. Resolve environment-specific credentials at runtime and refresh tokens or resolve generated fixture variables where supported. Missing mandatory evidence or unverified equivalence yields INCONCLUSIVE unless a blocker is established. Testbed checks cannot be dismissed to obtain PASS.
4. **Run detail → Case detail → Evidence.** Show deterministic findings before advisory diagnosis. Use the result ID and pointer when linking to individual findings. Show attempts with target/executor distinction, attempt number, time, duration, correlation and reason. Show target timeouts, invalid JSON and unsupported content types explicitly. Offer full-run redacted report download and return to the same case/filter context after inspection.
5. **Replay again.** Open a prefilled form using the original baseline and candidate metadata. Revalidate current environment and approval availability. Submit a new run only on confirmation.

### Status, diagnosis and CI

| Domain | Labels and behavior |
| --- | --- |
| Run lifecycle | QUEUED, RUNNING, COMPLETED, ERROR. Queued and running views display “Verdict pending.” |
| Terminal verdict | PASS when all mandatory cases complete without a blocking finding. FAIL when a blocking finding is established. ERROR covers executor/configuration failure with incomplete mandatory evidence. INCONCLUSIVE covers insufficient mandatory evidence without an established blocker. CI fails closed for either incomplete verdict and on timeout. |
| Finding severity | BREAKING, WARNING, INFO, INCONCLUSIVE. Render rule ID, reason, evidence path and expected/actual values. “No findings” describes a successfully compared case without findings. |
| Task state | PENDING, RUNNING, SUCCEEDED, RETRY WAIT, TERMINAL ERROR. SUCCEEDED means the observation was persisted. Surface retry reasons and each attempt. Transient infrastructure retries are capped at two. Schema/status mismatches, uncertain mutation outcomes and target HTTP errors by default remain as observed. |
| Diagnosis | NOT REQUESTED → QUEUED → RUNNING → COMPLETED, INSUFFICIENT EVIDENCE or ERROR. Show Disabled when policy prevents external analysis. Request/retry is available when configured for a failed case. Retain deterministic evidence while analysis is pending or unavailable. A verified evidence link opens the exact excerpt. |
| Latency | Default to ten measured samples per version and endpoint after warm-up, under comparable concurrency and conditions. Flag a warning only above both +30% and +50 ms median increase. Blocking requires explicit project policy. Show small-sample p95 as exploratory. |
| GitHub Actions | Start the candidate and dependencies in an isolated CI network and seed test data. Submit using a scoped token, approved revision ID, registered environment and commit SHA. Start the project agent with its own token and locally injected target credentials. Poll the hosted API to a deadline, upload redacted JSON/JUnit-compatible results and fail for FAIL, ERROR, INCONCLUSIVE or timeout. Diagnosis is optional and separate. |

The Settings design uses 30-day execution payload and log retention by default and a 1 MiB response cap. Approved revisions are retained until explicitly retired. Token rotation requires confirmation and shows the replacement secret once if the deployment supports UI rotation. Use deployment-managed controls where configured. Keep raw credentials and sensitive payload fields out of UI observations, previews, exports, logs and model input.

For bounded differential testing, follow Capture → Review → Approve → Replay with a fresh reference snapshot. Simultaneous two-target execution and traffic-derived or intelligent test generation remain P2.

## Shared states and navigation

- Keep project and run context in the URL. Returning from a detail view restores selection, filters and pagination. Announce route changes by moving focus to the destination heading after navigation.
- Show an inline loading state for local operations and a skeleton for an initial data fetch. Preserve rendered content during background refresh. Disable a pending action and keep the accessible action label.
- Distinguish empty records from zero matching filters. Offer the relevant Create, Import or Clear filters action. For recoverable failures, keep the last data and offer a contextual retry.
- Use a confirmation for approval, token rotation, fixture retirement and discarding an edited form. Keep the original screen on cancel. Put focus back on the invoking control when an overlay closes.
- Announce save, copy, import and approval success without stealing focus. Use persistent inline recovery messages for errors and concise status announcements for terminal progress changes.
- Where P1 is unavailable, show a clear unavailable state for diagnosis or latency evidence. Core comparison, reports and release gate remain reachable.

## Freeze and verification boundary

This revision freezes the screen inventory, navigation, responsive rules, UI states and interaction decisions for implementation. The HTML exports use sample data. Agent changes are page-local previews. The failure examples illustrate alternate states. They do not represent live health checks or changes to the displayed run. The React/TypeScript implementation will bind the flows to authenticated API operations, including validation, persistence, execution progress, report downloads and CI. ADD §17 leaves authentication, enrollment protocol and redaction details open. Example agent versions, heartbeat ages and policy IDs are illustrative. Technical design still owns the precise fixture schema, JSON Schema dialect, REST schema and database design identified in the PRD.
