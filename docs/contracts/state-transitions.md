# Invariant state transitions

The transitions below describe the lifecycle contract across milestones. The functional scheduler creates one functional task per case. Opt-in latency adds a warm-up and ten measured tasks for read-only cases. Read-time expiry, hosted P0 CI execution and local advisory diagnosis are implemented. Physical evidence purge remains planned. See the [system guide](../system-guide.md#2-architecture-at-a-glance) and [audit](../implementation-status.md).

Draft for implementation review. PostgreSQL owns lifecycle state and the canonical verdict. A state change applies only after its transaction commits. Use the API's existing status names and fields. [REST contract](../api/rest-contract.md) · [Agent protocol](../api/agent-contract.md) · [PostgreSQL schema](../database/README.md)

## Transition rules

- Serialize project-scoped writes with the project row lock proposed in the SQL draft. Recheck authorization, state and preconditions under the lock. Use the database wall time after locking for expiry checks. A lease and run both close at their stated timestamp.
- Commit related changes together. Scheduling writes the plan, outbox rows and REST receipt. Claiming writes the lease and attempt. Completing an attempt writes its outcome, task transition and receipt. Finalization writes the case summaries, run verdict and evidence cutoff.
- Use conditional writes against the current state. Duplicate delivery, polling, exact receipt recovery and an out-of-order event can leave state unchanged. A stale writer cannot move a task or run backward.
- The state tables describe the MVP events. A new replay starts with a fresh submission key and creates a separate run. Manual review records intent and leaves earlier verdicts fixed.

## Run lifecycle and CI verdict

Capture and replay share the same execution lifecycle. Capture links to a draft baseline and always has a null verdict. An active replay also has a null verdict.

| From | Event and guard | To and durable effect |
| --- | --- | --- |
| New | Authorized submission validates the environment, revisions and task plan, then commits | `QUEUED`. Pin inputs, deadline and task counts. An exact authorized submission retry returns the original IDs. |
| `QUEUED` | First eligible claim commits before deadline | `RUNNING`. Durable readiness, publishing and general agent heartbeats leave the run queued. |
| `RUNNING` | Every planned task has settled, with no mandatory task in `TERMINAL_ERROR` | `COMPLETED`. Persist the terminal time, evidence cutoff, and replay verdict where applicable. |
| `RUNNING` | Every planned task has settled and at least one mandatory task is in `TERMINAL_ERROR` | `ERROR`. Preserve completed evidence and publish the replay verdict where applicable. |
| `QUEUED` or `RUNNING` | Deadline is reached with unsettled work | Fence active leases and settle all unfinished tasks as `TERMINAL_ERROR` before finalizing. Use `ERROR` if any mandatory task is terminal error. Otherwise use `COMPLETED`. A run with no first claim closes directly from `QUEUED` to `ERROR`. |
| `COMPLETED` or `ERROR` | Later report reads, exact retries, reviews, diagnosis or evidence expiry | Terminal state, case summaries and canonical verdict remain fixed. |

Compute the replay verdict from committed state in the following order after all tasks settle.

| Priority | Condition | Verdict |
| --- | --- | --- |
| 1 | Any established `BREAKING` finding, including an optional case or an enabled P1 latency gate | `FAIL` |
| 2 | Mandatory execution or configuration failure prevented required work from completing | `ERROR` |
| 3 | Required reference, comparison or equivalent-testbed evidence is insufficient | `INCONCLUSIVE` |
| 4 | All mandatory comparisons completed with sufficient comparable evidence | `PASS` |

For example, a verified breaking status change and an unrelated mandatory timeout produce lifecycle `ERROR` and verdict `FAIL`. A retained response with missing required body evidence may produce lifecycle `COMPLETED` and verdict `INCONCLUSIVE`. CI releases only on terminal `PASS`. Its own polling timeout blocks release and leaves the server to finalize at its deadline. P1 diagnosis remains advisory. P1 latency findings and missing comparable timing affect the verdict only when the latency gate is enabled. The canonical execution error rules use the functional task. The pinned latency gate can fail a read-only case on a measured regression or make it inconclusive when comparison conditions are missing.

Each case starts `PENDING` in the public case view, including while its tasks are running or waiting to retry. Once every planned task settles, it becomes `TERMINAL_ERROR` if any task ended in terminal error, or `SUCCEEDED` if all recorded observations. Count that case once in completed progress. A case may have a breaking comparison while its execution state is `SUCCEEDED`. Publish a replay case verdict once its work settles, using the same precedence within the case. Task counts include logical tasks only. Attempt counts and reasons are displayed separately.

## Dispatch, leases and attempts

The outbox publisher claims a due event, releases database locks, publishes, and marks it published only if its publisher claim is still valid. Expired publishing claims make events eligible for another publish. The dispatcher sets the task's ready marker durably before acknowledging Kafka. Publication alone confers no claim eligibility.

| Task from | Event and guard | Task to and effects |
| --- | --- | --- |
| New | Scheduling creates a task | `PENDING` with no ready timestamp. A replay's optional case with no usable approved reference is created as `TERMINAL_ERROR` with `OPTIONAL_REFERENCE_MISSING` and no agent attempt. |
| `PENDING` | Matching dispatch event arrives and the run is open | `PENDING` with the ready timestamp set once. Redelivery leaves the timestamp intact and cannot make a terminal task claimable. |
| Ready `PENDING` | Agent scope, protocol, capacity, retry budget and deadline permit claim | `RUNNING`. Increment attempt number and fence, set owner and expiry, and write a `RUNNING` attempt. |
| `RUNNING` | Current owner renews the matching live attempt and fence | `RUNNING`. Extend the lease without shortening it or exceeding the run deadline. |
| `RUNNING` | Valid `OBSERVED` submission | `SUCCEEDED`. Finalize attempt as `OBSERVED` and persist the sanitized observation, findings and receipt. Includes received HTTP errors and observed mismatches. |
| `RUNNING` | Valid retryable `EXECUTION_ERROR` with attempts and time remaining | `RETRY_WAIT`. Finalize the attempt as `EXECUTION_ERROR`, fence and clear its lease, and persist the receipt and due time. |
| `RUNNING` | Lease expiry, revoked agent or removed binding, with safe retry eligibility | `RETRY_WAIT`. Finalize the attempt as `LEASE_LOST`, fence and clear its lease, and persist the reason and due time. There is no result receipt for a control-plane lease loss. |
| `RUNNING` | Permanent execution error, exhausted retry policy, or uncertain mutation | `TERMINAL_ERROR`. Persist `EXECUTION_ERROR` with a receipt for an accepted submission, or `LEASE_LOST` for control-plane recovery. Fence and clear the lease. |
| `RETRY_WAIT` | Retry becomes due while run remains open and an attempt is still permitted | `PENDING`. Preserve dispatch readiness and clear retry time. The next claim creates a fresh attempt and fence. |
| `PENDING`, `RUNNING` or `RETRY_WAIT` | Run deadline reaches unsettled work | `TERMINAL_ERROR`. Fence live work, finalize any active attempt as `LEASE_LOST` and keep prior attempts and receipts. |
| `SUCCEEDED` or `TERMINAL_ERROR` | Duplicate dispatch, late heartbeat or late uncommitted result | Terminal state remains fixed. An authorized exact result retry can still recover its original receipt. |

Use the contract's maximum of three total attempts and minimum retry delays of one then two seconds. A safe task can retry for control-plane lease loss or `TRANSIENT_EXECUTOR_FAILURE` while time remains. A target timeout or an unreachable target closes the task by default. Treat abandoned mutation leases as uncertain. A submitted mutation failure needs `NOT_SENT` and a server-recognized pre-send reason to be retryable. **Proposed v1 interpretation** Treat the current generic transient reason as insufficient for a mutation retry. A future rule can explicitly classify a pre-send failure reason. Keep P1 warm-up and measured tasks subject to their pinned order and safety plan.

For result uploads, recheck the current credential and scope first. Validate the request and look up a stored receipt for the original agent, attempt and fence before checking current lease freshness. The same key and canonical payload returns the stored receipt within the credential's usable window. An already committed attempt with a changed payload or key returns `409 RESULT_CONFLICT` for its authorized owner. An uncommitted stale attempt returns `409 STALE_LEASE` for an otherwise in-scope caller. A redaction or shape rejection creates no receipt or transition. An agent with a live lease can submit a safe execution error afterward. Retrying a result upload resends sanitized evidence with the same key and never repeats the target request.

## Baseline, fixture and import lifecycle

| Record | Transition | Guard and effect |
| --- | --- | --- |
| Baseline | New → `DRAFT` | Schedule its capture and pin the suite in one transaction. Display capture status separately. |
| Baseline | `DRAFT` → `APPROVED` | Require current ETag, authorized human confirmation and rationale, and usable mandatory snapshots from a completed capture. Copy evidence and record approval in the same transaction. Incomplete or expired capture evidence leaves the draft unapproved. |
| Baseline | `APPROVED` → `RETIRED` | Require current ETag. Stop new replay submissions against it. Existing runs retain the pinned reference for their execution and evidence windows. |
| Review | New → recorded decision | Append authenticated reviewer, rationale and affected revisions. Acceptance of an intentional change still requires the explicit baseline approval action. Policy edits affect a newly captured and approved revision. |
| Fixture | New → `ACTIVE`, or `ACTIVE` → `ACTIVE` with new revision | Validate before creating or appending. Appending uses the expected current version. |
| Fixture | `ACTIVE` → `RETIRED` | Require current ETag. Exclude from new captures and preserve previously pinned fixture revisions. |
| Environment | Registered → retired | Require current ETag. Exclude from new submissions and retain the configuration revisions pinned by existing runs. A routing change follows the separate binding rules. |
| Import preview | Ready → consumed, expired or stale | Only the owner can commit the confirmed ready set. Revalidate and commit all ready rows atomically. An authorized exact retry recovers the original import result. Stale and expired previews require a new preview. |

## Agent access and evidence lifecycle

- An enrollment is usable until its expiry, consumption or invalidation. Exchange consumes it atomically and creates the agent credential. Reissuing a run enrollment invalidates the predecessor and revokes its issued agent as part of the same change. Revocation and binding removal fence affected attempts immediately.
- A CI token can authenticate until expiry or revocation. Issuing a replacement preserves CI run ownership via the stable CI identity. Authorization checks always use the presented token's current scopes.
- Derive displayed agent state from revocation, expiry and last seen, in that order. Before the first startup heartbeat use `AWAITING_HEARTBEAT`. Use `ONLINE` when there has been successful operational contact within the configured window, then `OFFLINE`. Environment readiness is a separate field. General readiness updates do not renew leases. Receipt-only recovery during the run credential's grace period does not reopen work.
- Report evidence as `AVAILABLE` for retained evidence, `MISSING` when required evidence was never usable, and `EXPIRED` for an existing payload removed by retention. Partial observations can remain visible alongside completeness findings. Expiry removes payloads after their window and preserves historical cases, verdicts and attempt receipts. An approved reference snapshot has its own lifetime.

## Diagnosis lifecycle (P1)

`DISABLED` is the presentation when external analysis is disallowed. `NOT_REQUESTED` means there is no request for the case. Neither needs a stored diagnosis row.

| From | Event | To |
| --- | --- | --- |
| No request, or a prior terminal request | Authorized request for a failed case while diagnosis is enabled | `QUEUED` as a new diagnosis row. The PostgreSQL diagnosis row is the durable queue item. |
| `QUEUED` | Worker obtains that request and still has authorization and policy enablement | `RUNNING` |
| `QUEUED` or `RUNNING` | Policy disallows analysis before work can finish, worker deadline expires, or the processing path fails | `ERROR`, with a safe reason. The UI shows `DISABLED` when disablement applies. |
| `RUNNING` | Eligible bounded evidence is insufficient for a supported hypothesis | `INSUFFICIENT_EVIDENCE` |
| `RUNNING` | Validated structured output with same-case evidence citations commits | `COMPLETED` |
| `RUNNING` | Provider fails or output is invalid | `ERROR` |

Use one active diagnosis request per case. Deduplicate by request ID, guard the terminal write against the current row state, and bound how long a queued or running diagnosis can remain active. A fresh retry creates a new request and preserves the prior history. The scheduler leases queued rows independently of Kafka. Requests expire after two minutes in queue or 20 seconds once started. After an uncertain provider send, a member can submit a fresh request with a new key.

## Acceptance checks

Exercise duplicate dispatch, a lost claim response, simultaneous claims at capacity, and result recovery both before and after lease expiry. Test stale fences, revocation and deadline races on both read-only and mutating tasks. Check that all tasks settle at deadline, optional missing evidence does not create a false blocker, and an established blocker survives other missing evidence. Also verify stale baseline approval, approval racing evidence expiry, and stable verdicts after purge or diagnosis. [Redaction rules and boundary checks](redaction-rules.md)
