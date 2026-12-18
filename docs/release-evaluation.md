# Invariant release evaluation

15 December 2026. Part 6 is evaluated on a local checkout. The Sydney installation and its GitHub Actions run record cover the earlier Part 5 pilot. The release checklist separates the two environments.

The [16 December PRD audit](prd-project-audit.md#verification-in-this-review) records the latest local smoke checks and live Sydney beta observations. The held-out corpus, load measurements, and historical GitHub Actions results below retain their original test dates and configurations.

## Environment and records

| Item | Evaluation configuration |
| --- | --- |
| Workstation | AMD Ryzen 5 5600H, 12 logical CPUs, 14 GiB usable RAM, Linux 7.3.8 Arch |
| Runtime | OpenJDK 21.0.13.1, Spring Boot 4.1.3, Node.js 26.15.0, Python 3.14, Brave |
| Data and transport | Docker Engine 29.10.1 and Compose 5.8.1. Disposable PostgreSQL 17.12, Kafka 4.1.1, Redis 7.4 and loopback HTTPS with a temporary CA |
| PostgreSQL migrations | New database applied Flyway V1–V4. Restart against the same database verified all four checksums and no new migration |
| Workload | Deterministic labels were fixed before the measured runs. API checks used synthetic sanitized observations. The latency and performance tests used the packaged Java agent and controlled HTTP targets. The performance target had a 100 ms nominal wait |
| Hosted CI | Sydney EC2 t3.small Standard, PostgreSQL and Kafka on loopback, Caddy public HTTPS, operator access over Systems Manager |

Reproduce the local product checks from the [P1 runbook](p1-runbook.md), [local workspace guide](../README.md), and [system guide](system-guide.md#7-run-and-verify-locally). Live deployment and cleanup instructions are in the [Part 5 guide](part-5-deployment-guide.md).

## Regression quality

The canonical backend comparator correctly classified **40 of 40** held-out inputs. There were 20 true positives, 20 true negatives, zero false positives, zero false negatives, and zero unclassified cases. Precision, recall and F1 were each 100% on this corpus. The target was at least 90% precision and recall.

| Category | Correct / cases |
| --- | --- |
| HTTP status | 4 / 4 |
| Required properties, including escaped pointers | 4 / 4 |
| Type changes | 4 / 4 |
| Blocking value and array changes | 4 / 4 |
| Invalid or absent body | 2 / 2 |
| Compared headers | 2 / 2 |
| Unchanged responses | 5 / 5 |
| Optional additions or removals | 5 / 5 |
| Ignored value changes | 5 / 5 |
| Numeric tolerance, ordering and advisory value changes | 5 / 5 |

These are synthetic cases exercised through the actual capture, approval, replay and result APIs. The corpus has no external production data and no cases labeled inconclusive. Missing mandatory evidence was exercised separately in the latency and reliability checks. [Comparison fixtures](../evaluation/held-out-comparison.json)

## Repeated latency and evidence

The packaged agent sent one functional request, one warm-up and ten measured requests per version. A controlled 160 ms target delay produced a 195.0 ms reference median and a 360.5 ms candidate median, an increase of 165.5 ms or 84.87%. Exploratory p95s were 201 ms and 397 ms with ten samples each. The advisory replay stayed PASS and appeared in the trends endpoint. With an explicit latency gate the measured threshold breach produced FAIL. Missing gated measurements produced INCONCLUSIVE. A required-field removal produced FAIL at `/active`.

A scoped evidence upload rejected an unrecognized free-text value and rejected linkage to a different commit. An exact upload retry kept its receipt. The diagnosis stub returned a stable case evidence link and verified that another case could not read it. Forced provider outage and forged citation IDs produced diagnosis ERROR while the replay stayed FAIL.

## Advisory diagnosis

The diagnosis evaluation uses 20 explicit synthetic log/diff signals with independent expected categories and two cases with no usable evidence. It checks predicted causes, source evidence, and abstention. The local protocol stub classified 20 of 20, returned only valid references and abstained on both evidence-free cases. In the initial 15 December live Groq run, 11 of 20 labeled cases completed and all 11 matched their expected category. Nine returned `PROVIDER_ERROR`; the adapter intentionally withholds provider response details, so the underlying cause was not established. Two evidence-free cases correctly abstained without a provider call. All returned citations were valid and supporting, with zero unsupported claims. Median provider latency among completed calls was 842 ms. The initial top-1 accuracy was 55% across all 20 labeled cases, counting provider errors as unclassified. [Stub results](../evaluation/results/diagnosis-stub-2026-12-15.json) · [Live Groq results](../evaluation/results/diagnosis-groq-2026-12-15.json) · [Diagnosis inputs](../evaluation/held-out-diagnosis.json)

On 16 December, the same held-out scenarios used the project settings API and the configured live Groq `openai/gpt-oss-20b` endpoint. At an eight-second minimum request interval, **19/20 (95% top-1 accuracy)** labeled cases matched, **100%** of citations were valid, zero returned causes lacked supporting evidence, and both evidence-free cases abstained. One call returned `PROVIDER_REQUEST_REJECTED`. Median completed-call latency was **1,106 ms**. The 19 completed calls used 6,463 input and 7,952 output tokens, equivalent to about **USD 0.004** at published uncached rates before any free usage. The app now distinguishes rate limits, authentication failures and request rejection without logging provider responses. [Paced Groq results](../evaluation/results/diagnosis-groq-paced-2026-12-16.json) · [Groq rate limits](https://console.groq.com/docs/rate-limits) · [Groq model and prices](https://console.groq.com/docs/model/openai/gpt-oss-20b)

## Throughput and overhead

The evaluation protocol calls for three measured replays per size and width after a warm-up. The initial run completed the 100-case set. The follow-up completed a warm-up and three measured 500-case replays at concurrency 10. Throughput counts durable observations per elapsed replay second. The backend records queue wait from task creation to lease. The lease-to-result span minus agent-measured target HTTP estimates internal processing overhead including worker preparation, localhost TLS and result handling. The estimate excludes the final transaction commit and is specific to this test topology. p95 uses nearest rank.

The first attempt passed the 100-case cells and timed out while polling the first 500-case replay. The backend logged a transient database connection error during that run. Only one observation had completed when the harness stopped. The follow-up bounds receipt settlement to its own case, uses a cheap incomplete-task check before final aggregation, and allows the JDBC connection limit to be tuned. The follow-up benchmark uses 24 database connections and a larger backlog on the synthetic target. Its earlier partial measurement recorded 8.26 requests/s and 1,192.95 ms p95 lease overhead. A fresh isolated database run then completed one warm-up and three measured 500-case repetitions at concurrency 10. The measured throughput was 35.15, 34.37 and 32.27 observations/s, meeting the 20/s target in all three repetitions. Lease overhead p95 was 121.48, 117.76 and 128.99 ms, missing the 100 ms target in all three. HTTP p95 stayed 102–103 ms against the controlled 100 ms target. The queue p95 was 13.26–14.73 seconds, so end-to-end completion is still queue dominated. These numbers describe this local machine and setup, not cloud capacity. At that point the 500-case concurrency-1 and concurrency-5 cells remained unmeasured and the overhead target remained open. [Initial benchmark](../evaluation/results/benchmark-initial-2026-12-15.jsonl) · [Earlier partial run](../evaluation/results/benchmark-partial-2026-12-15.jsonl) · [Three-repetition follow-up](../evaluation/results/benchmark-resume-2026-12-15.jsonl)

The 16 December local follow-up completed the 500-case concurrency-1 and concurrency-5 cells with three measured repetitions after a warm-up. All six measured runs had 500 durable observations and zero task errors. [Raw results](../evaluation/results/benchmark-500-widths-1-5-2026-12-16.jsonl)

| Concurrency | Observations/s | Elapsed | HTTP p95 | Queue p95 | Processing overhead p95 |
| --- | --- | --- | --- | --- | --- |
| 1 | 5.07–5.87 | 85.23–98.63 s | 102 ms | 79.85–93.27 s | 11.24–17.73 ms |
| 5 | 24.74–25.02 | 19.98–20.21 s | 102 ms | 17.13–19.05 s | 58.52–67.13 ms |
| 10 | 33.05–50.95 | 9.81–15.13 s | 102 ms | 9.27–14.12 s | 52.28–128.72 ms |

The concurrency-10 rerun used a fresh local stack with the same 24-connection pool. Three measured runs had 500 observations and zero task errors each. All passed the 20 observations/s target, and only one met the 100 ms overhead target. [Concurrency-10 raw results](../evaluation/results/benchmark-500-width-10-2026-12-16.jsonl)

## Reliability and CI

| Check | Observed behavior |
| --- | --- |
| Duplicate Kafka delivery | Republished 100 copies of a settled event. Consumer offset advanced from 29 to 129 with zero lag. Count of tasks, results, attempts and receipts remained `1/1/1/1`. |
| Disconnect, stale fence and retries | A replacement agent recovered the same read-only task under a higher fence. A stale lease was rejected. The retry smoke exhausted three attempts and finished ERROR. |
| Uncertain mutation | A lost mutation lease finished ERROR after one attempt. The prior worker's late result was rejected. |
| Redis outage | A completed replay returned the same PostgreSQL-backed progress and PASS verdict after Redis stopped. The full hybrid suite passed after Redis recovered. |
| Incomplete evidence | Incomplete gated latency was INCONCLUSIVE. Retry exhaustion and an unavailable hosted worker produced ERROR. Zero false passes were observed in these probes. |
| Local HTTPS CI | The updated checkout exercised scoped token listing, ownership, rotation and revocation. The seeded clean target passed, the missing field failed at `/active`, and both exported report formats excluded the local credential canary. |
| Hosted CI | [Clean run](https://github.com/parthivkola/invariant/actions/runs/49490795145) passed. [Breaking run](https://github.com/parthivkola/invariant/actions/runs/49490802596) failed at `/active`. [Unavailable-worker run](https://github.com/parthivkola/invariant/actions/runs/49490809913) blocked in ERROR with zero attempts at the 15-minute deadline. The original staging verification inspected JSON and JUnit XML for all three runs. |
| Browser on the local checkout | Brave passed sign-in, capture/approval, replays, focus, diff, import, pagination, exports and offline recovery. The P1 checks opened the trends point, the measured case, and the cited evidence with focus return at 1440, 834 and 390 px. |

The cloud evidence uses one seeded workflow revision with selectable responses. Two actual candidate commits and a downstream production release job remain open. Cloud performance overhead was not measured. High availability, physical evidence purging and public multi-user identity are outside the deployed pilot.

## Release checklist

| Deliverable | Location |
| --- | --- |
| Setup and local execution | [README](../README.md), [Compose](../compose.yaml), [P1 runbook](p1-runbook.md) |
| Architecture and data model | [System guide](system-guide.md#2-architecture-at-a-glance), [database relationships](database/README.md) |
| Contracts and fixtures | [REST](api/rest-contract.md), [OpenAPI](api/openapi.json), [agent](api/agent-contract.md), [fixture formats](formats/README.md) |
| Gate and evaluation automation | [GitHub workflow](../.github/workflows/invariant-gate.yml), [CI runner](../scripts/ci-replay.py), [P1 evaluation](../scripts/evaluate-p1.py), [benchmark](../scripts/benchmark-replay.py), [duplicate test](../scripts/check-duplicate-dispatch.sh) |
| Demo and operating guides | [Demo order](p1-runbook.md#demo-order), [deployment, recovery, cost and teardown](part-5-deployment-guide.md) |
