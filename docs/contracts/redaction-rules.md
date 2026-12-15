# Invariant redaction and evidence rules

The functional baseline and replay path implements local target credential resolution and agent evidence shaping in `TargetRequest` and `ResponseRedactor`. `RunEvidence` validates the received shape, and `ExecutionService.saveObservation` recomputes comparison from the sanitized evidence. The P1 diagnosis boundary forwards only allowlisted event codes, finding rule IDs, severity and opaque citation IDs. Clients reduce logs and diffs to allowed categories before upload. See the [system guide](../system-guide.md#5-important-design-choices) and [verification status](../implementation-status.md).

Version 1 draft for implementation review. The agent sanitizes target observations before comparison, local retry storage or upload. The control plane validates the uploaded representation before persistence and restricts each later use to authorized sanitized evidence. [Fixture and policy formats](../formats/README.md#redaction-policy) · [Observation and result schemas](../api/openapi.json) · [State transitions](state-transitions.md)

## Where data can cross

| Boundary | Allowed data | Handling |
| --- | --- | --- |
| Fixture, project configuration and claim | Authored nonsecret request fields, environment IDs and aliases, explicitly nonsecret configuration URLs, local secret reference names, pinned policies and approved sanitized observations | Resolve actual target URLs and credential values on the agent. Reject literal credential values in protected request headers and keep values out of queries, bodies and stored configuration. |
| Agent result or local retry journal | Validated sanitized observation, findings and safe evidence issues, or an allowlisted execution error. Include opaque IDs, timing and safe testbed version IDs. | Keep raw response bytes, target credentials, local target URL mappings and unfiltered request/response headers in the execution process. The journal stores the same sanitized result and key to be retried. |
| API errors, logs, traces, metrics and Kafka | Opaque IDs, timings, known event names and reason codes | Redact browser, CI, enrollment and agent credentials at ingress and on clients. One-time credential responses go only to the authorized recipient. Exclude credential values, request/response bodies, full target URLs, query values, raw exception text and unfiltered headers from diagnostics. Kafka events use identifiers. |
| Browser evidence and JSON/JUnit reports | Authorized sanitized observations, stable pointers, finding metadata and permitted values, evidence availability and historical verdicts | Serialize only fields intended for that view. Escape HTML and XML for their destinations. Keep result payloads out of error messages and JUnit output by default. |
| P1 CI evidence and external diagnosis | Up to 12 same-case evidence records with allowlisted event codes or backend finding categories | Validate queued evidence again before disclosure. Keep model output advisory and validate it before storage or rendering. |

Use structured logs with allowlisted fields and credential-safe reason codes. A log event can retain the correlation ID when its input is malformed or unsafe. Use the same rule in access logs, interceptors and HTTP client logging. [OWASP Logging Cheat Sheet](https://cheatsheetseries.owasp.org/cheatsheets/Logging_Cheat_Sheet.html#data-to-exclude)

## Agent pipeline

1. **Load the pinned inputs and enforce bounds.** Load the exact redaction policy revision and format version in the claim. Check supported fixture/comparator versions and evaluate comparison-policy conflicts with redaction before the target call. Read under the pinned response cap, at most 1 MiB of decoded body bytes by default. Bound decoding and parsing and reject duplicate JSON keys. Release raw buffers after processing and keep them out of logs and retry state.
2. **Classify the response using local bytes.** Normalize the media type and assign one of the body states below. Preserve the HTTP status when a response was observed. Retain elapsed time and safe metadata. A parser error message may contain input and is replaced by the typed state or a safe reason code.
3. **Project headers and redact valid JSON.** Lowercase and validate header names. Drop `authorization`, `proxy-authorization`, `cookie`, `set-cookie` and `x-api-key`, plus project `removeHeaders` and any credential-bearing names declared via fixture secret references. Emit only safely selected headers and the normalized media type in `headers.content-type` where it is known. A compared header that is known to be filtered is a configuration conflict. Reserve `content-type` for safe classification and reject it in `removeHeaders` or as a fixture header backed by a secret reference.
4. **Record removals and compare.** Apply `removeBodyPaths` using the original parsed JSON tree so rule order cannot affect path resolution. An ancestor removal covers its descendants. An empty pointer removes the whole JSON body. Remove matched object members, including members within array items. An absent member is a no-op. A pointer resolving directly to an array element fails sanitization to preserve positional meaning. Emit safe actual removal paths and header names in `redactedPaths` and `redactedHeaders` once each in sorted order. Use the sanitized representation for comparison and include only independently supportable findings. Capture and replay use the same pinned rules.
5. **Check the complete outbound envelope.** Check observation keys and values, selected headers, pointers, findings, evidence issues and metadata for unsafe content. Check known locally resolved credential values and their known token parts for accidental echoes in retained material. Removal metadata can itself be sensitive if it contains an unsafe key. If the agent cannot safely represent evidence, suppress it and submit the safe fallback described below. Secret detection supplements configured removals and safe fixture data. A successful scan alone cannot establish that arbitrary content is safe.

Comparison exclusions apply after redaction. Adding an ignored path never authorizes its value for storage, logs, reports or the model.

## Body states and evidence effects

| Body state | Agent produces it when | Body field |
| --- | --- | --- |
| `JSON` | A complete supported JSON value parses and can be sanitized | Sanitized value, including JSON `null` if present |
| `EMPTY` | The response carries no body bytes, such as a normal bodyless HEAD response | Omitted |
| `REDACTED` | The root pointer intentionally removes a complete JSON body | Omitted. Record `redactedPaths: [""]`. |
| `INVALID_JSON` | A complete body with a supported JSON media type cannot be parsed safely | Omitted |
| `UNSUPPORTED_CONTENT_TYPE` | A nonempty body lacks a usable supported JSON media type | Omitted |
| `TRUNCATED` | The response body cannot be read completely under the response cap | Omitted. Suppress the partial bytes. |

Classify capped, unsupported and malformed bodies before applying JSON Pointer rules. Keep their typed evidence even when the policy has a root removal. Use a safe execution error when a timeout or transport failure prevents an observation. A missing or malformed value can be a confirmed breaking change only when the rule has sufficient independent evidence. Use these outcomes for the rest.

| Condition | Result handling |
| --- | --- |
| Removed field is covered by an applicable ignore and no remaining rule depends on it | The retained observation can be usable. Any explicit schema still validates the sanitized public shape. |
| Either side removes unignored evidence needed by a rule | Record `REDACTED_EVIDENCE` and mark the affected comparison incomplete. Do not treat the removed value as an observed deletion or a JSON null. For an explicit schema, conservatively withhold schema conclusions if removal reaches outside the declared ignored paths. |
| Redaction obscures a required array key or members needed for unordered matching | Mark that comparison incomplete rather than guessing item identity or membership. Keep findings from independent comparisons. |
| The target returned a response and the remaining observation can be safely submitted | Use `OBSERVED`, even for an HTTP mismatch, typed body failure or partial comparison. State completeness and persist findings for evidence the comparator could establish. |
| The observation itself fails sanitization, or any part of the result envelope would expose unsafe content | Suppress the unsafe envelope. Submit only `EXECUTION_ERROR` with `REDACTION_FAILED` and the applicable request certainty. When a target response was received, use `MAY_HAVE_REACHED_TARGET`. |
| API rejects a submitted result at the validation boundary | Return a safe `422` and create no receipt. With a still-valid lease the agent may submit the fallback `REDACTION_FAILED` or `RESULT_VALIDATION_FAILED` as appropriate. Do not rerun the target call. |

A mandatory capture without usable reference evidence stays unapprovable. For replay, an established blocker takes precedence over missing evidence or an executor error elsewhere. An incomplete mandatory comparison without an established blocker gives `INCONCLUSIVE`. An outright sanitization failure that prevents the mandatory task from recording any usable observation is an execution `ERROR` in the absence of a confirmed blocker. [Verdict precedence](state-transitions.md#run-lifecycle-and-ci-verdict)

## Control-plane validation and evidence use

- At ingestion, authorize the project and run or enrollment scope, then check the operation's schema, size limits, normalized representations and allowed fields. For an agent result, check the receipt or active fence as specified by the agent protocol. Validate result content against the pinned redaction rules and required evidence. Reject unexpected headers, values retained at paths that should have been removed, invalid body-state combinations and unsafe metadata. Treat agent output as trusted-workspace evidence with server-side checks. The control plane sees only what the agent uploads.
- Validate evidence references at use time. An authorized reader can open a sanitized excerpt by its evidence ID. Expired or unavailable content renders its evidence status and never falls back to storage, a remote URL or local logs.
- Compute the run cutoff from completion time and pinned retention days. Purge detachable payloads and log/diff excerpts without changing durable verdicts, receipt data or safe finding metadata. Keep approved reference snapshots through retirement and the retention needs of already pinned replays. A newly selected redaction revision applies through a new capture and approval. Existing references keep their pinned representation.
- Treat manual review text, CI excerpts and model output as untrusted data. Present safe text with output encoding. Use stable safe messages in logs and exposed API errors.

## P1 log, diff and model inputs

1. CI or the browser selects bounded **already sanitized** log or diff excerpts before upload. Apply source-side controls for credentials, local paths and sensitive text. Response JSON Pointer rules apply to HTTP observations. Log and diff excerpts have their own ingestion policy. Accept the authenticated source, candidate commit and excerpt, never an arbitrary URL to fetch.
2. The server enforces the current limits of 16,384 characters per excerpt and ten references per submission. Recheck project, ownership or visibility, candidate SHA, expiry and sanitization. Reject unsafe or unclassifiable input rather than storing it. Evidence assembly selects only the authorized minimum needed for the current case.
3. Check diagnosis opt-in and evidence availability before submitting. Treat logs, diffs and target text as data in the model request. Send no credentials or raw payloads and provide no execution capability. If usable evidence is insufficient, abstain. Validate the returned JSON, verify all citations are from the supplied same-case evidence set, and encode the result for display. Provider failure, invalid citations and absence of evidence preserve the deterministic gate. [OWASP LLM Prompt Injection Prevention Cheat Sheet](https://cheatsheetseries.owasp.org/cheatsheets/LLM_Prompt_Injection_Prevention_Cheat_Sheet.html#structured-prompts-with-clear-separation)

## Acceptance checks

| Scenario | Verify |
| --- | --- |
| Local credential canary appears in a request header and is echoed in a response header, body value or dynamic key | No canary in agent uploads, retry journal, logs, traces, database, reports or model requests. Unsafe evidence produces only a safe error when it cannot be projected. |
| An ignored path also has a redaction rule | The value is removed before any upload. The ignored field alone does not create a regression. The sanitized schema still checks independent required fields. |
| The same field is removed only by the sanitizer versus actually absent from an otherwise complete candidate | The removal metadata separates insufficient evidence from a proven structural change. |
| A redaction rule targets an array item directly or hides a keyed item's identity | The direct removal fails sanitization. Missing keyed identity is reported as incomplete comparison when the rest of the observation is safe. |
| Malformed JSON, unsupported body, truncated response, bodyless HEAD and JSON `null` | Each uses the correct body state and payload presence. Independent status/header findings are still available. |
| Intake rejects raw sensitive fields, and retry arrives after the original acceptance | Rejected payload creates no receipt. Exact authorized retry of an accepted sanitized payload returns the receipt. |
| Capture approval, policy revision and evidence purge | Capture and replay with the same baseline use the same sanitizer revision. Purge does not change a verdict and does not remove an approved snapshot needed by eligible runs. |
| Excerpts contain a fake instruction or the provider cites another case | The content cannot trigger actions. Cross-case or unsupplied citations are rejected. |

The first diagnosis release accepts structured event codes. A future free-text excerpt pipeline needs a reviewed sanitizer and canary coverage before any text leaves the workspace. [Limits and provider setup](../p1-runbook.md)
