# 12. Architectural decisions and trade-offs

| Decision visible in the code | Reasoning and cost |
| --- | --- |
| Modular monolith plus a separate agent | Configuration and execution writes share one database transaction. The agent's network and credential boundary stays independent. Project-wide transactions simplify correctness and serialize some unrelated work in a project. |
| Pin immutable inputs | Stable identifiers and snapshots make old replays explainable after edits. Storage grows and retention must protect references. |
| Ship opaque Kafka events | Durable database state anchors readiness and delivery deduplication. A broker record on its own is insufficient to execute a task. |
| Recalculate comparison server-side | The backend makes the authoritative verdict from sanitized observations and pinned policy. This adds processing and still relies on trusted agent/operator evidence for the raw target and testbed. |
| Default conservative comparison and mutation handling | Required structural violations block. Missing mandatory evidence disallows PASS. Automatic safe recovery is useful for reads, but a mutation with uncertain delivery may have side effects already. |
| Keep Redis optional | It reduces terminal read and claim-counter load. Conservative fallback deliberately changes the quota while preserving correctness. |
| Explicit approval and review history | A human makes intentional reference changes auditable. An extra action is required even when the author records acceptance. |
| Dev-only session and host/Compose split | The local workflow is reproducible without hosted identity. It requires matching configuration across processes and a separate production security design. |

These rationales describe trade-offs evident from the implementation. The repository history does not capture a separate approval rationale for every dependency or intermediate design choice.

# 13. Important concepts to remember

- Check the latest revision for editing and the pinned revision for replay.
- Read both lifecycle status and verdict. A complete replay can fail and a capture has no replay verdict.
- Separate initial request retries, message redelivery, attempt retries and replaying again. Each has a different scope and identity.
- A sanitized body is evidence with explicit limitations. If a required input was redacted or missing, completeness must account for it.
- Understand persisted outcomes before looking at presentation. JSON diff explains change while the deterministic comparator owns its significance.
- Use controlled target evidence and verify setup before trusting a capture. Version labels are attestations.
- Check the route implementation and migration when a contract or static design spans future milestones.

# 14. Glossary

| Term | Meaning here |
| --- | --- |
| Baseline | Approved reference at a specific capture identity, with frozen suite and sanitized usable observations. |
| Fixture and revision | Stable authored test identity and one immutable version of its request, schema and policy. |
| Testbed | Execution context with version and concurrency evidence and, where applicable, isolation/reset attestations. |
| ETag | Entity tag representing current editable resource version, checked using If-Match. |
| Receipt and digest | Durable acknowledgement and hash of accepted request intent used to validate exact retries. |
| Scope | Credential authorization boundary by project and environment, optionally one run. |
| Lease and fence | Time-limited claim and version used to reject late writes. |
| Outbox | Database table of publishable work notifications committed with the work. |
| Observation and finding | Redacted response evidence and an interpretation with rule ID, severity and pointer. |
| Verdict and state | Canonical final assessment and separate workflow lifecycle field. |
| JSONB, UUID and SHA | PostgreSQL binary JSON representation, universally unique identifier, and secure hash algorithm. A commit SHA refers to a Git object identifier. |
| P0, P1 and P2 | Core initial features, following MVP features, and later scope respectively in the PRD. MVP means minimum viable product. |
| JUnit-compatible XML | Test-shaped export consumed by reporting tooling. It can represent Invariant verdicts independently of which framework implements the tests. |

# 15. Interview and revision questions

1. **Why use a baseline ID instead of “latest known good”?** A submission needs a reproducible reference. An ID pins earlier observations, fixtures, redaction and comparison rules across future edits.
2. **Why are ETag and idempotency both needed?** The tag protects edits from stale state. The key protects an identical operation from duplicate creation when its response is lost.
3. **Can an HTTP 500 from the target be a successful attempt?** Yes. An observed HTTP response can be committed successfully. Its status difference can still make the case and run fail.
4. **Why mark Kafka readiness before committing the offset?** If acknowledgement happens first and the consumer crashes before its database update, the task could stay unclaimable.
5. **How do you debug a queued replay?** Check its run/agent scope and readiness, outbox publish state, Kafka consumer offsets and task readiness, then active claims and deadlines.
6. **What stops a disconnected worker from overwriting its replacement?** A live-lease check compares owner, attempt and current fencing version. Old accepted receipts can be recovered by an authorized exact retry.
7. **Does one durable result imply exactly one target request?** No. A lost safe attempt can be followed by another request. The task records one logical resolution, and unsafe uncertainty stops automatic retries.
8. **Why validate in both agent and server?** The agent has raw context and removes sensitive evidence before upload. The server validates the accepted shape, checks against frozen inputs and recomputes canonical comparison.
9. **What happens when a required pointer is redacted?** The comparator considers masking and evidence requirements. A mandatory run can remain inconclusive without an independently established blocker.
10. **How would you test state precedence?** Create a replay with an established blocking finding and another mandatory execution error, wait for settlement and assert FAIL rather than PASS or ERROR. Then remove the independent blocker to exercise mandatory error alone.
11. **Why might the browser test pass in an empty workspace and stop in a populated one?** Sign-in routes to Projects when no project exists. It routes to Overview when a project already exists. The script assumes the empty-workspace landing.
12. **Where would you implement a purge worker?** Start from the invariant that approved snapshots and pinned references remain available. Inspect the read-time expiry and SQL schema before adding a bounded scheduled transaction. Tests need concurrent approvals and replays across the cutoff.

# 16. Current status and next steps

The [status audit](../implementation-status.md) is the handoff into Part 5. It names implemented features, tested requirements and gaps. Before hosted work, be able to draw both authentication boundaries, trace a claim lease and receipt, and run an isolated failing replay with an explainable field pointer. Retain the source and test anchors from the [file reference](file-reference.md) when beginning a new session.
