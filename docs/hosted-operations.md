# Sydney pilot operations

The single-host Sydney beta uses EC2, Docker PostgreSQL and Kafka, and an HTTPS Caddy edge. Run operator commands through Systems Manager. Do not expose database or broker ports.

## Alerts and spending

- `Invariant-pilot-monthly` is a project-wide USD 20 monthly AWS Budget before credits and refunds, with actual-spend email alerts at 80% and 100%. A budget sends notifications; it does not stop resources. Review credits and any hard spend limit separately in **AWS Settings → Billing**.
- The Sydney SNS topic `invariant-pilot-ops` has a confirmed email subscription. It accepts CloudWatch alarm publication scoped to the pilot alarm prefix. A deliberate disk-alarm state change exercised the action; CloudWatch recorded successful delivery to SNS. This was not a disk incident.
- Five-minute alarms cover HTTPS readiness, backup age (24 hours), root disk usage (85%), available memory (10%), and EC2 status checks. The custom sampler uses the local HTTPS edge with the public certificate name; this does not replace external reachability monitoring. Two breaching samples trigger notification. Missing samples are ignored because the pilot is intentionally stopped between sessions; there is no autonomous recovery.

## Backup and restore

- `invariant-backup.timer` runs daily at 16:00 UTC with catch-up on boot. PostgreSQL produces a consistent custom-format logical dump. The service checks the archive table of contents and uploads with S3-managed encryption and SHA-256 metadata. The scoped host role can only write encrypted scheduled archives and the latest checkpoint; it cannot read or delete historical dumps.
- `recovery/scheduled/` expires after 14 days. `recovery/latest-checkpoint.dump` is refreshed after every successful backup and does not expire during a long pause. Neither historical verified dump is covered by the rotation rule.
- The agreed recovery-point target is **24 hours of writes while running**; the recovery-time target is **60 minutes**. These are targets, not guarantees. A failed backup can exceed the data-loss target. Logical dumps do not provide point-in-time recovery. Before every deliberate stop, run `sudo systemctl start invariant-backup.service` and confirm a new checkpoint exists in S3.
- The 16 December drill downloaded the 343,894-byte encrypted checkpoint, verified its SHA-256, restored it into a new PostgreSQL database, and checked the result in **1.61 seconds** on the existing host (1.34 seconds for the scratch restore and query). It recovered 20 runs, six workspaces, seven approved baselines and 119 baseline observations, with zero orphaned baseline observations. This does not measure full EC2/platform reconstruction.

## Hosted failure drill

- A synthetic replay stayed queued without a verdict while Kafka was stopped. After Kafka came back, the agent leased the task and the backend was restarted. Public readiness returned in **101.69 seconds**.
- The old lease was fenced. The task completed on attempt 2 with a single durable result and a terminal PASS verdict. A separate replay exhausted three attempts and finished with ERROR.
- The hosted retention worker purged both synthetic runs after their expiry was advanced for the drill. The underlying observation payloads were removed, the approved baseline snapshot fingerprint stayed identical, and the earlier replay retained its PASS verdict with evidence marked EXPIRED. A new replay, `324c72e1-7cc2-485f-ae11-7bc085d2d574`, used that baseline and returned PASS with evidence available. Exact result resubmission returned the original receipt.

## Clean-host recovery drill

On 16 December 2026 the drill launched a fresh Sydney Ubuntu 24.04 `t3.small` with encrypted gp3 storage and no inbound access. It installed Java and Docker, started PostgreSQL 17 and Kafka, verified the release artifact and encrypted checkpoint, and restored into a fresh database. The recovered database contained 20 runs, six workspaces, seven approved baselines and 119 baseline observations with zero orphans. PostgreSQL restore took **5.922 seconds**.

Backend readiness and Kafka topic creation passed. Launch to readiness took **5 minutes 1 second**. A loopback workspace then created a synthetic capture, approved it, and replayed it using the scoped agent API with Kafka dispatch. The replay passed **6 minutes 54 seconds** after launch. The drill used temporary local settings and synthetic agent observations. Public TLS, Cognito sign-in, and restoration of protected hosted settings and LLM keys still need a full service cutover rehearsal. The checkpoint was approximately 35 minutes old at launch. That is its observed age, and the pilot's scheduled recovery point objective is 24 hours.

## Terminal failures and execution metrics

1. Open the failed run and its affected case. Record the run ID, attempt number, and correlation ID from **Attempts**. Check the worker's online status and environment binding for unclaimed work. For executor errors, compare the recorded reason and whether the request may have reached the target.
2. For a transient read-only failure, restore the worker, broker, or target and submit a new replay against the same approved baseline after fixing the cause. Keep the original run as the incident record. For an uncertain mutation, reconcile target-side effects first and obtain explicit approval before sending another mutation.
3. On the operator host, run `sudo invariant-execution-metrics 60` to report one hour of run starts, completions, errors, retries, terminal-error tasks, queue and outbox depth, and cumulative target and processing-overhead latency buckets. The sample excludes identifiers and payloads. The script uses the authoritative database, a read-only transaction and a five-second query timeout. The repository includes this sampler for the next install. Scheduled CloudWatch alarms currently cover host and backup health.

### Operator procedure

1. Retrieve the checkpoint and its `sha256` object metadata from the private Sydney bucket using authenticated access or a short-lived presigned download. Secure the local file; neither the dump nor the URL belongs in logs.
2. On a host with the compatible PostgreSQL container, run `sudo /usr/local/sbin/invariant-restore-drill /path/to/checkpoint.dump SHA256`. This creates and removes a scratch database, never overwrites the live database, and checks relation counts and orphaned snapshots. Compare the counts and pinned baseline evidence to your recovery expectation.
3. For actual recovery, provision the [hosted stack](hosted-customer-runbook.md), restore into a fresh target database, and recover the separately protected deployment configuration and any configured LLM encryption key. Start the backend after restoring the database. Check Flyway, HTTPS readiness, sign-in, and a fresh replay. Measure that entire process separately.
4. After recreating the host, install the [operations units](../deployment/ec2/install-operations.sh) with the selected Region, private bucket, instance ID and HTTPS hostname. Enable `invariant-health.timer` and `invariant-backup.timer`. Run the backup service once, check the object metadata, restore it into scratch, and confirm the CloudWatch notification route. Retain the bucket deliberately if deleting the current stack.
