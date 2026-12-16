# Invariant execution agent contract

Functional claims use sample index 0. Opt-in read-only measurements use warm-up index 1 and measured indices 2–11. The `work` and `poll` commands use one slot and renew before target execution. A supervised pool can report its verified concurrency in each mapping. A worker immediately requests new work after settlement and backs off when idle or throttled. The 10-second renewal cadence is a protocol design for work requiring ongoing renewal. The current target execution limit is five seconds. See the [system guide](../system-guide.md#3-how-a-customer-workflow-should-work) and root [local runbook](../../README.md) for the HTTPS path. The EC2 pilot uses scoped CI credentials for run-owned bootstrap and revocation. The control plane schedules and rolls up repeated samples. Upgrade old agents before measuring with a new backend.

Draft for implementation review. The agent initiates outbound HTTPS to the control plane, executes fixtures against registered client-side test targets and returns sanitized evidence. PostgreSQL owns dispatch readiness, leases, attempt receipts and canonical outcomes. PRD v1.2 FR-03/05/06/08/10 and ADD v1.1 §§5–7 and 9–13 govern the protocol. [REST conventions](rest-contract.md) · [OpenAPI draft](openapi.json) · [State transitions](../contracts/state-transitions.md) · [Redaction rules](../contracts/redaction-rules.md)

## Enrollment and authorization

A workspace member uses the browser project enrollment route for persistent agents bound to explicit environments. CI can use the run enrollment route with `agents:bootstrap` after submitting its own replay. The run enrollment route binds the identity to exactly that run and its candidate environment. A persistent agent can voluntarily narrow claims to a run.

An enrollment secret expires after five minutes or the run deadline, whichever comes first, is hashed at rest, and is atomically consumed to create one revocable agent identity and bearer credential. The exchange returns the credential once. If the response is lost, revoke the created identity, or invalidate the unused enrollment, before issuing a replacement. Reissuing a run enrollment automatically invalidates the prior run enrollment and revokes its issued agent, if any. For a persistent agent use the enrollment invalidation route, then issue a new enrollment. A run credential expires at the run deadline and may authenticate for receipt recovery only for 10 minutes afterward. Revocation always takes effect immediately. Persistent credential rotation uses a replacement enrollment and independent revocation of the old identity. Agent access, enrollment, revocation and bindings are audited.

The server derives identity and scope from the credential. Claim, renewal and result writes enforce current project, environment binding, optional run restriction and active credential. Revoking an agent or removing its binding fences affected leases in the same authorization transition. In-flight requests can have reached the target before revocation. The server applies the lease-loss recovery rules below. Completion preserves the agent identity in historical attempts. Changes to local or pinned target settings never grant extra cloud scope.

## Wire operations

Paths are relative to `/api/v1`. All operations are `POST` except enrollment invalidation. See the [schemas](openapi.json) for the complete wire types.

| Path | Request and outcome |
| --- | --- |
| `/agents/enroll` | Enrollment bearer plus `agentVersion` and `protocolVersion`. Returns 201 with agent ID, credential, project, bindings, optional run ID and credential expiry. |
| `/agents/heartbeat` | Agent bearer plus reported version and per-environment readiness with safe reason codes. Returns 200 with server time and heartbeat interval. Updates last seen and readiness without renewing leases. |
| `/agents/tasks/claim` | Agent bearer plus `environmentId`, optional/required `runId` for persistent/run-scoped identities, and `capacity` equal to available local slots. Returns 200 with server time, zero or more tasks, and minimum poll delay. |
| `/agents/tasks/{taskId}/heartbeat` | Agent bearer plus `attemptNumber` and `leaseVersion`. Returns 200 with server time and current/new lease expiry. |
| `/agents/tasks/{taskId}/result` | Agent bearer, per-attempt `Idempotency-Key`, fenced attempt identity and one sanitized result variant. Returns 200 with durable receipt. |
| `DELETE /agent-enrollments/{enrollmentId}` | Browser session. Invalidates an unused project enrollment or revokes its issued persistent agent (204, repeatable). Run credential administration uses the run enrollment and agent revoke routes. |

Version 1 is carried as integer `protocolVersion` in enrollment, agent heartbeat and the `X-Agent-Protocol-Version` header on operational requests. These must agree. The server rejects an unsupported version with `409 AGENT_PROTOCOL_UNSUPPORTED` and lists supported versions. The startup heartbeat checks compatibility before claims, and immutable claims identify fixture, comparison engine and redaction policy versions. An agent reports a configuration failure if it cannot execute a pinned format. See the [fixture and policy formats](../formats/README.md) for version 1 claim inputs and sanitized observation rules. Additive response fields are optional for readers. An incompatible wire change requires a new protocol version.

An agent reports readiness immediately after startup and every 15 seconds thereafter. No successful operational request in 45 seconds means offline; a recent heartbeat can still report an environment misconfigured. Readiness is advisory for scheduling and the UI. Calls recheck authorization regardless of heartbeat state. Use safe readiness reason codes such as `LOCAL_MAPPING_MISSING` or `SECRET_REFERENCE_MISSING`.

## Claims, leases and local execution

- Dispatch marks tasks durably ready before acknowledging Kafka. A claim can lease only eligible ready tasks within its credential scope and deadline. Select and lock tasks atomically, create the attempt, then return the lease. Duplicate Kafka deliveries cannot create another logical task. Its identity is the tuple of run, fixture revision and sample index.
- Proposed defaults are a 15-minute run deadline, 5-second target timeout, project concurrency 5 and maximum 10, and claim capacity 1–10. The server grants at most the intersection of capacity and remaining agent, run and environment limits across concurrent claims. Return zero tasks when there is no work. Poll empty claims with jittered backoff starting at one second and capped at five seconds, respecting any longer server delay. On 429 or 503 use `Retry-After` when present. A lost claim response consumes its leased slots until expiry. A repeat poll can claim different eligible tasks and never returns a lost claim as fresh work.
- A granted task carries `taskId`, `runId`, mode, attempt number, monotonically increasing lease version, expiry/deadline, sample identity, pinned fixture/environment/policy revisions, execution budgets, and approved sanitized reference for replay. Capture has no approved reference. A replay reference supplies the approved functional observation first and includes its recorded testbed conditions when available. Missing approved conditions make equivalence inconclusive. Treat lease expiry as exclusive using server time. Use monotonic elapsed time locally with a safety margin. Start target HTTP only with sufficient lease and deadline budget. Proposed lease length is 30 seconds, renewed every 10 seconds and capped at the run deadline. Renewal requires active matching ownership and fence and never shortens the expiry. A task heartbeat cannot resurrect a lost lease.
- Execute one bounded request per granted attempt. Resolve the base URL and credential references locally. Resolve and validate the final scheme/host/address against the pinned allowlist and local configuration before connecting. Explicit local configuration is required for approved private or loopback destinations. Disable redirects, reject link-local and metadata destinations, and apply the pinned timeout, response cap and mutation policy. For a mutating fixture require the configured isolated/resettable target and recorded isolation/reset evidence. If authorization, renewal or local configuration fails, stop starting requests and cancel outstanding local work where possible.
- Redact before comparison/upload with the pinned representation version. A sanitized HTTP observation contains status, selected headers, body state, normalized permitted JSON, and elapsed time. The payload records missing or redacted mandatory inputs explicitly. Invalid JSON, unexpected content type and truncated bodies use typed states, never raw fallback bodies. The agent reports deterministic findings and testbed conditions; the control plane validates the fence, versions, schema, safe content and evidence completeness before canonical persistence. Credential values, raw headers/bodies and sensitive local paths stay local.
- A capture reports observations and completeness. A replay compares against the pinned sanitized reference and reports structural findings. A received HTTP response, even an HTTP error or mismatch, is submitted as `OBSERVED`. Timeout, missing local input or other executor failures use `EXECUTION_ERROR` with a reason and target-traffic certainty. A case can be inconclusive even with a saved observation. For P1, the proposed cloud rollup uses the same versioned deterministic latency calculation over committed measured samples per case. A pinned sample plan assigns warm-ups and measured work, orders warm-up before measurements, and records comparable concurrency/conditions. Only the rollup can emit a latency blocker. Disable gated latency until the P1 path and comparability checks are implemented.

## Local functional runner

Build with `./mvnw -pl agent -am verify`. The command accepts one `ClaimedTaskView` JSON file and one operator-owned mapping file and prints its `ResultWrite` JSON to standard output.

```sh
java -jar agent/target/invariant-agent-0.1.0-SNAPSHOT.jar execute claim.json local-targets.json
```

Map the claim's environment ID to an explicit target. The claim still controls the allowed host names and identifies permitted credential references. This is a loopback example for an environment with ID `controlled`.

```json
{
  "targets": {
    "controlled": {
      "baseUrl": "http://127.0.0.1:8089/test",
      "allowPrivate": true,
      "testbed": {
        "seedVersion": "seed-1",
        "dependencyVersion": "mock-1",
        "settingsVersion": "dev-1"
      }
    }
  }
}
```

Use fixture headers such as `"authorization": {"secretRef":"INVARIANT_TEST_AUTH"}` and supply that variable to the agent process from the local secret source. The variable contains the full header value, including the authentication scheme where applicable. Keep the mapping file local. Use safe identifiers for testbed versions. The command records concurrency 1 for the single execution slot. For mutation, set `allowMutations` in the mapping only for a controlled isolated target after confirming reset, and record `isolationConfirmed` and `resetConfirmed` in both the mapping and claim.

The local runner accepts fixture and redaction format 1, comparison engine `"1"`, and the functional sample at index 0. It uses the local clock for claim expiry checks and reserves a 250 ms margin. Smaller pinned limits apply up to five seconds and 1 MiB of decoded body bytes per request. The local runner caps request bodies at 64 KiB, and body decoding supports identity and gzip. The runner emits a safe error result when it has an attempt identity and execution fails. Input files or attempt identifiers it cannot read exit with status 2. Follow [the local capture and replay smoke checks](../../README.md#useful-checks) for complete capture and replay examples. Use the Kafka-backed worker for authenticated claim delivery, lease renewal and result submission. P1 latency samples remain separate.

## Kafka-backed worker

Set `INVARIANT_DISPATCH_ENABLED=true` in an HTTPS backend. The PostgreSQL outbox publishes opaque event IDs to `invariant.tasks.v1`, and the Kafka consumer records readiness before acknowledging delivery. Configure `INVARIANT_DISPATCH_BOOTSTRAP`, `INVARIANT_DISPATCH_TOPIC`, `INVARIANT_DISPATCH_GROUP` and `INVARIANT_DISPATCH_REPLICAS` for the broker. Use a unique topic and consumer group for each control plane database. The loopback workspace routes for direct execution are available when dispatch is disabled.

A workspace member issues a project enrollment with environment bindings or a replay enrollment scoped to one run. The enroll and agent endpoints require HTTPS. The server stores credential digests and returns the enrollment and agent credentials once. Use the JVM trust store for the control-plane issuer.

```sh
java -jar agent/target/invariant-agent-0.1.0-SNAPSHOT.jar enroll https://localhost:8443
java -jar agent/target/invariant-agent-0.1.0-SNAPSHOT.jar work \
  https://localhost:8443 "$environment_id" local-targets.json pending-result.json "$run_id"
```

Supply the one-time enrollment secret in `INVARIANT_ENROLLMENT_CREDENTIAL`. Keep the returned `agentCredential` private and supply it in `INVARIANT_AGENT_CREDENTIAL` for `work` or `poll`. Omit the run ID for a project agent that should accept any run for the selected environment. The packaged worker uses one slot. It renews its lease immediately before the bounded target request, and `poll` performs one claim cycle. Use a writable local directory and a separate result journal path per agent scope. Pending sanitized results are saved with their idempotency key in an owner-only file and retransmitted before any new claim. The server grants a 30-second lease, expires or fences leases in PostgreSQL, and retries eligible read-only work at most twice. Revoked credentials lose access to both leases and receipts.

## Commit and recovery

`OBSERVED` requires an observation, findings (possibly empty), testbed metadata and completeness status. `EXECUTION_ERROR` requires an allowlisted reason and `requestState` of `NOT_SENT` or `MAY_HAVE_REACHED_TARGET`. The server decides retry eligibility using its pinned request classification and the submitted reason. The attempt receipt includes `receiptId`, task and attempt, `committedAt`, task state at commit and `taskResultId` when present. A receipt for a retryable failure acknowledges the attempt and leaves the task eligible for another attempt.

Commit the receipt, attempt terminal observation/error, task transition, and any result/findings in one transaction. Check current credential and scope first. Then look for a receipt bound to task, attempt, fence, owning agent and idempotency key before applying the active-lease test. An authorized exact duplicate gets the original receipt even after lease expiry or task settlement, within the credential's usable lifetime. A different payload with that key or a second key for an already committed attempt returns `409 RESULT_CONFLICT`. An uncommitted write with a wrong owner/fence, expired lease or closed run returns `409 STALE_LEASE` to an otherwise in-scope agent. Out-of-scope task IDs return 404.

When replaying its journal and receiving `STALE_LEASE`, the worker drops the saved result and resumes polling. The control plane decides whether the task qualifies for a new attempt. `poll` returns `{"claimed":false}` for that cycle.

On a lost acknowledgement, resend the identical result and key. Keep outstanding sanitized submissions and keys across reconnects using protected local storage until acknowledged, rejected, or the recovery window ends. On agent restart, resend completed local submissions and leave execution of in-flight attempts to server recovery. A result retry never reruns target HTTP. A 422 redaction or validation rejection creates no receipt. When the lease is still active, report a sanitized execution error if safe evidence cannot be submitted. A 401, 403, 404 or stale-lease response stops work for that authorization or lease.

| Event | Server policy |
| --- | --- |
| Successful observed result | Persist once, move task to `SUCCEEDED` and recompute the case/run outcome. A mismatch remains evidence. |
| Safe transient executor failure or lost lease | Persist attempt reason, fence the old lease and use `RETRY_WAIT` before requeueing with a fresh attempt. At most two retries after the initial attempt, with minimum delays of one then two seconds. V1 retry reasons are `TRANSIENT_EXECUTOR_FAILURE` and control-plane lease loss. A target timeout or unreachable target terminates by default. |
| Mutation failure | Move to `TERMINAL_ERROR` if the outcome is uncertain. An abandoned mutation lease is always uncertain. A retry requires `NOT_SENT` and a server-classified pre-send reason. The v1 draft's generic transient reason is insufficient for a mutation retry. |
| Target HTTP error, schema/status failure, or permanent executor/configuration error | Preserve the observation or terminate the failed attempt and task. |
| Run deadline | Fence outstanding work, mark all unfinished tasks terminal and aggregate from committed evidence. Receipt recovery can still succeed for earlier accepted results. |

The dispatcher and reconciler enforce these transitions with durable conditional writes. A claim is limited per authenticated agent in ten-second windows. With `INVARIANT_EXECUTION_REDIS_ENABLED=true`, Redis permits up to 60 polls per window and caches terminal progress for five minutes. If Redis is disabled or unavailable, PostgreSQL permits up to 24 polls per window. A 429 includes a `Retry-After` delay. Active progress and all verdicts come directly from PostgreSQL. Kafka interruption leaves outbox work pending. A control-plane write failure allows HTTP result resubmission with the same key after recovery.

## Review and acceptance

Confirm the proposed TTLs, lease and polling intervals, run bootstrap ownership and claim limits. Verify concurrent claims, duplicate dispatch, exact receipt recovery after lease expiry, changed-result conflicts, stale leases, deadline races, revoked and cross-project credentials, disconnects for safe and mutating requests, queue recovery and a credential canary at each upload boundary. Exercise the written CI order against a private controlled target.
