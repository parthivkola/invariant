# Invariant PRD v1.4 audit

16 December 2026. This compares the current source and the live Sydney beta against the [MVP requirements](Invariant%20%E2%80%94%20Product%20Requirements%20Document%20%28MVP%29.md). The [implementation status](implementation-status.md) and [release evaluation](release-evaluation.md) contain earlier test evidence. The audited application fixes were deployed in revision `4f72696`.

**FR-00 follow-up.** One tester completed real-inbox signup, created a workspace, then reset their password and confirmed they still owned the workspace on hosted revision `4f72696`. The local smoke additionally covers unverified email and expired invitations. A second real-inbox signup and the empty-workspace invitation and revocation check later passed on the Sydney beta.

**Release assessment.** The capture, approval, and replay loop is usable on the beta. The two-workspace execution matrix and GitHub release gate passed their Sydney acceptance scenarios. Public launch acceptance is open for the remaining identity flows, abuse controls and operator recovery. The paced Groq run cleared the P1 diagnosis targets. Processing overhead at concurrency 10 remains inconsistent.

The [student MVP closeout](implementation-status.md#student-mvp-closeout) records the accepted coursework and portfolio scope.

## Deferred public-release work

- **FR-00 public onboarding and operator access.** Verify public signup abuse controls, hosted unverified-email and expired-invitation feedback, and recovery when the sole owner has lost their verified inbox. Audit access through the private operator path. The live tenant execution matrix already passed.
- **FR-06 and §7 operations.** The USD 20 budget, alarms, daily backups, database restore, broker outage, restart recovery, retry exhaustion and retention drill have evidence. Clean-host readiness and a synthetic replay passed. Rehearse production TLS, protected configuration recovery and Cognito sign-in. Exercise the documented terminal-error workflow and install the locally verified on-demand execution counters and histograms. [Operations evidence](hosted-operations.md)
- **FR-02/09/10/11 workflow gaps.** Draft policy preview passed locally. Hosted deployment of the preview, safe demo record cleanup and broader hosted accessibility coverage remain. Testbed seed/reset and credential refresh still depend on customer-side setup. The hosted 10- and 100-case checks and the first-user demo already passed.
- **FR-04/07 and §8 evaluation.** The 500-case matrix is complete. At concurrency 10, throughput cleared 20 observations/s in all three repeats. Processing-overhead p95 ranged from 52.28 to 128.72 ms, with two repeats above 100 ms. v1.4 scopes diagnosis to the OpenAI-compatible adapter. The paced Groq run scored 19/20 with both evidence-free cases abstaining. The PRD still lists repeated latency in both P0 functional criteria and P1 scope. [Release measurements](release-evaluation.md)

## Functional requirements

| PRD | Source and evidence | Outstanding acceptance |
| --- | --- | --- |
| FR-00 · Identity and tenant isolation | Hosted Cognito authorization code with PKCE, verified email, server-side session and CSRF. Workspace ownership, invitations, revocation, and quota enforcement in V6/V7 and the security/project packages. The Sydney matrix passed across browser sessions, CI and agent credentials, imports, exports, evidence, retries, and background retention. | Second independent signup and live invitation acceptance and revocation passed. Verify hosted unverified-email and expired-invitation feedback, branding, and owner recovery beyond a verified-email password reset. Test rate and abuse controls for public signup and unauthenticated API traffic. Audit private operator access and recovery. |
| FR-01 · Projects, environments, fixtures | The Sydney beta imported ten unique fixtures with zero invalid or duplicate rows and captured and replayed all ten. The JSON and JUnit exports did not contain the synthetic credential canary. | — |
| FR-02 · Baselines | Baseline and review services enforce explicit approval, immutable pins and an auditable disposition. Prior smoke covers stale approval, retirement, and original-revision replay. | Local draft policy preview passed through the API and keyboard checks at desktop, tablet, and mobile widths. Hosted acceptance is pending. Hosted cutoff and pinned snapshot preservation passed. |
| FR-03 · Replay | The Sydney beta captured and replayed 100 unique fixtures using the published Java agent. The replay completed 100/100 with PASS and zero task errors. Hosted retention and credential-redaction checks also passed. | Measure representative hosted production workloads beyond the controlled synthetic exercise. |
| FR-04 · Comparison | Shared deterministic comparator and backend settlement cover status, selected headers, schema, field paths, tolerant values and array rules. Historical held-out comparison achieved 40/40. P1 latency measurement records comparable samples, exploratory p95, and requires explicit gating. | Resolve the PRD priority wording for latency, which appears in the P0 functional criteria and in the P1 scope. Repeat the full performance matrix on the release build. |
| FR-05 · Verdicts | PostgreSQL-backed terminal verdicts and exact findings. Prior seeded evidence exercises structural FAIL, insufficient evidence, and unavailable-worker ERROR. | The Sydney matrix and CI gate verified report parity and fail-closed verdicts. Maintain this evidence for release candidates. |
| FR-06 · Durable execution | Transactional outbox, Kafka dispatch, authoritative PostgreSQL, fenced leases and idempotent result receipts. Redis is optional on the deployed beta. Historical tests show zero duplicate logical results across 100 deliveries and safe retry recovery. | Hosted outage, restart, lease fencing, retry exhaustion, and post-expiry replay passed. Fresh-host database, backend and Kafka recovery passed. Full production configuration and identity cutover remain. [Operations evidence](hosted-operations.md) |
| FR-07 · AI diagnosis | Asynchronous, advisory diagnosis, stable evidence IDs, encrypted project keys and allowlisted OpenAI-compatible endpoints. The existing stub passed 20/20 and abstained on both evidence-free cases. The paced live Groq evaluation passed 19/20 with 100% valid citations and both evidence-free cases abstaining. | Confirm deployed behavior when the adapter changes go live. One provider request was rejected during the paced evaluation. |
| FR-08 · CI | The GitHub-hosted gate is wired to the current Sydney beta with a new approved baseline and scoped token. Clean, breaking and unavailable-worker runs produced PASS, FAIL and ERROR respectively, with JSON and JUnit reports. Signed agent publishing now requires the gate to return terminal PASS. | Fresh-user download and attestation verification passed in the Lamp Shop walkthrough. Rotate the scoped gate token before future releases as needed. |
| FR-09 · Dashboard and reports | React routes cover paginated history, verdicts, exact field diffs, attempt timeline, reports and P1 trends. | Verify the current release's hosted UX, downloads and accessibility, with a customer identity and permissions. |
| FR-10 · Suite evolution and modes | Capture/replay uses pinned fixture and policy revisions. The agent checks declared environment equivalence and rejects uncertain mutation retries. Simultaneous differential execution and traffic-derived generation are P2. | Automated seed/reset, token refresh and generic generated-variable substitution remain limited. Document the manual controls customers must supply. |
| FR-11 · Guided demo | A fresh Sydney beta user verified the public agent attestation, imported Lamp Shop, enrolled both workers, captured and approved the baseline, and completed the clean replay. Follow-up warning and breaking replays produced the expected findings. The site now links to the signed agent, and all temporary demo agents were revoked. | Project/demo deletion remains unavailable; use a disposable workspace. |

## FR-00 tenant isolation

The hosted-profile smoke passed on 16 December 2026 with two separately authenticated owners, a local OIDC provider, and disposable PostgreSQL, Kafka, and Redis services. Replay submission now resolves the baseline within the caller’s workspace or CI project before loading capture details. The test covers both authorized operations and cross-workspace denials. The change was deployed to the Sydney beta as build `4f72696-fr00-b944cb26868d`. HTTPS readiness, release assets, Cognito redirects, and anonymous project denial passed after deployment.

| Path | Verified locally |
| --- | --- |
| Browser, workspace, and pagination | Separate project and run lists, scoped verdict counts, foreign resource denials, cursor binding, tab scoping, owner controls, invitation expiry and redemption, and membership revocation. |
| Fixture import and reviews | Foreign project and preview IDs are denied. Independent tenants can reuse the same idempotency key for different imports. Only an authorized caller can recover the import or review receipt. Foreign review subjects and finding IDs are denied. |
| CI and reports | Each project’s CI credential can submit and read its own runs. Foreign baselines, environments, enrollment, revocation and evidence are denied. JSON and JUnit reports stay scoped after the respective runs settle. |
| Agents and background workers | Real Kafka dispatch routes work within each project, and retry renews the same task under a higher fence. Foreign task renewal and result receipts are denied. Revocation blocks receipt access. The retention worker purges an expired run while preserving the other tenant's evidence and the approved baseline. |
| Evidence and diagnosis | A linked evidence item remains available to its owner. Foreign result IDs and evidence IDs combined with an owned result are denied, as are foreign diagnosis reads and requests. |

### Sydney acceptance run

On 16 December 2026, two different Cognito owners signed in through separate Brave contexts against Sydney build `4f72696-fr00-b944cb26868d`. The acceptance run used each owner's browser session, short-lived CI credentials, agent protocol clients, and one synthetic `FR-00 QA` project per workspace.

| Path | Hosted result |
| --- | --- |
| Browser | Both owners saw their own projects and received 404 for direct foreign project access and 403 when selecting the other workspace. Run lists, verdict counts and cursors stayed scoped. |
| Imports and reviews | Independent fixtures committed under a shared idempotency key. Foreign previews, revisions, and review findings were denied, and the owner could recover the same receipt. |
| CI and exports | Scoped CI tokens submitted independent replays, which settled FAIL and PASS. Foreign runs, baseline and environment IDs, bootstrap, and JSON/JUnit report access were denied. Authorized JSON and JUnit exports passed. |
| Agents and retries | Hosted dispatch assigned the right tasks. A transient error reissued the same task with a higher lease fence. Foreign claim, heartbeat, and result operations were denied, and revocation blocked result receipt access. |
| Evidence and background work | The owning browser could read linked evidence. Foreign evidence, result and diagnosis access was denied. The operator advanced the cutoff only for the synthetic failing run. The scheduled worker purged that run while preserving the other tenant's evidence and the approved baseline. |

Temporary credentials were revoked. The two QA projects remain because project deletion is unavailable. This run tested the live CI and agent APIs, not the GitHub-hosted workflow or Java client packaging. Live invitation acceptance and membership revocation were not repeated: the earlier attempt found Settings hides invitations until a project exists, and the local membership and two-tab checks already pass. A second new inbox signup, public abuse controls, and the full operator boundary remain open. See the [hosted runbook](hosted-customer-runbook.md#verify-two-hosted-workspaces).

### Empty-workspace invitation follow-up

The Sydney beta served the updated Settings frontend. A new user registered with an unused email, verified their inbox and created an empty workspace. In separate Brave contexts, the two owners were denied access before joining. The existing account could see its five projects while the new workspace had zero. The new owner created an invitation from Settings and the existing account accepted it as a member. The member could read the workspace's project collection and was denied owner controls. Revocation immediately denied access to the invited workspace, and the member retained access to their own workspace. The inviting workspace remained empty. The frontend build and keyboard checks passed at 1440, 834 and 390 px.

## FR-08 gate on the current Sydney beta

On 16 December 2026 a Java agent captured an authenticated seeded reference on the current Sydney control plane. GitHub Actions received the approved baseline, candidate environment and a project-scoped token. Commit `93b5cf0` wires the signed agent publisher to the gate on the same tagged revision; publishing requires a successful job and explicit terminal `PASS`. No tag was created and no agent was published during verification.

| Candidate | Commit | GitHub run | Verified outcome |
| --- | --- | --- | --- |
| Clean seed with worker | `93b5cf0` | [49784062275](https://github.com/parthivkola/invariant/actions/runs/49784062275) | COMPLETED/PASS; workflow succeeded; JSON and JUnit verified. |
| Breaking seed with worker | `9ac7956` | [49784069859](https://github.com/parthivkola/invariant/actions/runs/49784069859) | COMPLETED/FAIL at `/active`; workflow failed; JSON and JUnit verified. |
| Clean seed without worker | `93b5cf0` | [49784076634](https://github.com/parthivkola/invariant/actions/runs/49784076634) | ERROR at the normal deadline with zero attempts; workflow failed; JSON and JUnit verified. |

The two candidate refs resolve to distinct Git commits. The seeded demo mode selects the candidate response; these runs are not deployments of an external customer service. The GitHub gate token expires at 11:17 UTC on 17 December 2026. Rotate it and start the pilot before another release.

## Hosted 10- and 100-case acceptance

On 16 December 2026 the Sydney beta created a dedicated QA project separate from Lamp Shop. Preview and commit imported 10 distinct authenticated loopback GET fixtures with zero invalid or duplicate rows. The published and attestation-verified Java agent captured all 10, and a replay of the approved baseline passed all 10 in 4.92 seconds (run `06cd6514-c0c6-4b40-844d-69b0476835b1`). A second import added 90 distinct fixtures. A new capture and replay covered all 100, with PASS and zero task errors in 37.58 seconds (run `c44a8435-f08f-4aad-b7df-120b6f9f4d6c`).

Both runs exported the expected case counts in JSON and JUnit. Neither report contained the synthetic credential sent in the request and echoed in a protected response header. The test used a loopback target and concurrency three; it is case-count acceptance, not a production capacity measurement. Temporary QA agents were revoked. The project remains because project deletion is unavailable.

### Fresh-user Lamp Shop

A tester used a fresh workspace, verified the public `agent-v0.1.0` JAR against its GitHub signer workflow, and drove the guided project creation, three-fixture import, environment setup, worker enrollment, capture, approval and clean replay. Clean passed with no findings. Follow-up replays using the same workers retained PASS for the warning at `/priceCents` and returned FAIL for the breaking change at `/active`. All demo agents ended in REVOKED. The demo project remains.

Frontend commit `34bce0e` adds the default download and verification links under **Settings → Manage agents**. The keyboard download and verification links were checked at desktop, tablet and mobile widths. The frontend-only deployment left the control plane running.

## Live AWS and operations

- **Topology.** The selected Region used by the deployment is Sydney (`ap-southeast-2`). Confirm the project setting under AWS Settings → View all projects → Overview → Additional Info → Region. AWS inventory returned one running Linux `t3.small` in one availability zone, Standard CPU credits, required IMDSv2, an encrypted 20 GiB gp3 volume at included performance, and one attached Elastic IP. The EC2 security group has public TCP 80 and 443 only and Systems Manager reports the host online. HTTPS application health returned JSON with `UP`. The public readiness URL returned HTML from the SPA fallback. This review fixes that routing in the Caddy template.
- **Identity.** The Cognito Lite pool has deletion protection, email auto-verification, self-registration, and verified-email recovery configured. The app client has authorization-code flow with `openid` and `email`, token revocation, and HTTPS callback/logout URLs for the beta. Default Cognito mail has 50 messages per day per AWS project under the documented default quota. Test signup and recovery delivery before widening the beta. Evaluate Sydney SES and Classic Hosted UI branding with delivery volume and access requirements in mind. [Cognito quotas](https://docs.aws.amazon.com/cognito/latest/developerguide/quotas.html)
- **Data and recovery.** Two Sydney S3 buckets each hold one recovery dump, together about 344 kB, with S3-managed encryption and all four public access blocks. Their one-day expiration applies to `staging/`. That prefix was empty in both inventories. No owned EBS snapshots were returned. Both dumps are retained and have documented restores. Daily backup rotation, a 24-hour recovery point objective and measured restoration are recorded in the [operations guide](hosted-operations.md#backup-and-restore). The live EBS root deletes with the host, and the Elastic IP is outside the listed stack resources. [Recovery record](hosted-customer-runbook.md#hosted-service-status)
- **Monitoring and abuse controls.** The initial inventory found no Invariant alarms. The later operations rollout configured CloudWatch health and backup alarms with an SNS notification route. AWS inventory returned no Regional NAT gateway or ALB/NLB and no inspected WAF ACLs. The service has health, quotas and bounded claims. Verify an AWS Settings spend limit separately from budgets, and alert on host/volume pressure, public health, backup age and signup/email failures. A single-host beta has low idle costs and one failure domain. Establish measured saturation and recovery thresholds before introducing managed data services or adding replicas.
- **Architecture reconciliation.** The current app combines API, dispatcher and diagnosis in one process. Database scope inherits ownership through project keys, with request authorization in application code plus relational constraints. The ADD still needs updated tenancy and deployment diagrams. Record authorization boundaries for workers, retries and evidence, and include a precise deployment/backup manifest for the replacement beta.

## Cost analysis

USD before tax. AWS Cost Explorer returned **$0.06773** in estimated project-wide unblended usage for December 1–15 UTC and **$0.06773** in credits, for **$0.00** net when rounded to cents. The period ended at the start of December 16 UTC, before the replacement host launched. This is a billing snapshot for the entire AWS project. On December 16 AWS Free Tier reported **ACTIVE FREE**, **$119.93** credit remaining and scheduled expiry **15 June 2027 UTC**. The later operations rollout installed a USD 20 monthly budget with 80% and 100% actual-spend alerts. AWS Settings → Billing shows the current credit and spend-limit status. [AWS Free Plan](https://docs.aws.amazon.com/awsaccountbilling/latest/aboutv2/free-tier.html)

| Always-on cost | Quantity and Sydney rate | Monthly USD |
| --- | --- | ---: |
| Linux EC2 t3.small, Standard | 730 hours × $0.0264 | $19.27 |
| Encrypted gp3 root | 20 GiB × $0.096 per GB-month, included IOPS/throughput | $1.92 |
| One public IPv4 address | 730 hours × $0.005 | $3.65 |
| Cognito Lite | Direct sign-in within the first 10,000 monthly active users | $0.00 |
| **Baseline** | **Fixed resources and current low-volume identity assumptions** | **$24.84** |

The EC2 and gp3 unit rates came from the AWS Price List API for Sydney. S3 storage for the two current dumps rounds to less than one cent per month. S3 requests and growth, egress above the aggregated allowance, scaled email, new log ingestion and alarms, domain/DNS, taxes, GitHub Actions and bring-your-own LLM usage can add cost. PostgreSQL and Kafka are self-hosted on the instance and covered by the listed infrastructure. Cognito Lite direct sign-in above the free allowance begins at $0.0055 per monthly active user in the first paid band. [EC2](https://aws.amazon.com/ec2/pricing/on-demand/) · [EBS](https://aws.amazon.com/ebs/pricing/) · [IPv4](https://aws.amazon.com/vpc/pricing/) · [S3](https://aws.amazon.com/s3/pricing/) · [Cognito](https://aws.amazon.com/cognito/pricing/)

| Scenario | Estimated fixed cost | Implication |
| --- | ---: | --- |
| Keep the current beta online | $24.84/month | At that baseline, $119.93 corresponds to about 4.8 months of eligible usage, subject to credit terms and other project usage. |
| Retain storage and IP with instance stopped or running 60 hours | $5.57 or $7.15/month | Requires beta downtime. The EBS volume and allocated address continue to incur charges. |
| Move to Arm-based t4g.small | $21.05/month | Saves about $3.80/month when rounded independently. Requires ARM-compatible installer, images, tools and a tested restore. It still has 2 GiB RAM. |
| Resize to t3.medium | $44.11/month | Doubles RAM to 4 GiB. Evaluate memory and CPU credit data before changing. |

The clean-host recovery drill added a short Sydney EC2 session, encrypted storage, a temporary public IPv4 address, and an S3 staging upload. The fixed drill infrastructure is estimated at under USD 0.01 before credits and requests. AWS confirmed termination and removal of the instance's volume, network interface and security group. The staging JAR was deleted. The latest plan query during the drill returned ACTIVE FREE with USD 139.92 in remaining credits. AWS Settings → Billing shows the current spend and limit. The USD 20 budget is an alert and the current always-on fixed estimate exceeds it.

## Code revision and repository cleanup

- Hosted browser requests now carry the workspace being displayed. The API checks the verified user's current membership and scopes resource access to that workspace, including downloads. Existing clients can still use session selection.
- The worker discards a rejected stale-lease journal entry and resumes polling. Other result conflicts still surface a failure. It never repeats the target request as part of discarding that entry.
- Repeat Maven packaging rebuilds the unshaded agent JAR before shading. Both clean and incremental builds passed without duplicating the JAR's own classes. Existing notices about dependency metadata and deprecated APIs remain.
- The hosted edge routes Spring liveness and readiness probes. Hosted readiness includes the PostgreSQL check. The installer validates the supplied SHA-256 string and delays writing the installation marker until backing services come up. These are repository changes.
- Removed generated demo bytecode. The demo's existing ignore rules cover Python bytecode and the downloaded agent JAR. Demo origin examples, hosted API wording, and the historical deployment notes were aligned.

## Verification in this review

| Check | Result |
| --- | --- |
| Builds and packaging | Clean and repeat Maven builds passed. The packaged agent returned its version. The TypeScript and Vite production build passed. |
| PostgreSQL | A fresh backend applied Flyway V1–V7. The independent draft DDL applied to a separate PostgreSQL 17 database with 38 tables in the `invariant` schema. |
| Hosted identity smoke | A local OIDC provider and fresh database passed readiness with PostgreSQL, PKCE callback, independent owners, blocked cross-workspace access, verified-email invitation matching, owner-only operations, two-tab scoping, revocation, and provider sign-out routing. |
| Local browser | Passed at 1440, 834 and 390 px, including navigation, focus and recovery, changed-field evidence, fixture import, and both report downloads. |
| Local HTTPS and Kafka | Hybrid smoke passed for lease fencing, resumed polling after a stale journal result, bounded retries, pinned replay and mutation safety. The CI runner passed the clean candidate and blocked the missing field at `/active`, with redacted reports. |
| Lamp Shop | Three fixtures imported. Clean PASS, warning PASS with the price finding, and breaking FAIL with the required-field finding. |
| Deployment inputs | Hosted Caddy configuration validated, Compose rendered, installer shell syntax and invalid checksum handling passed, and OpenAPI and deployment JSON parsed. A clean EC2 install was outside this review. |
| Live HTTPS | Health returned JSON `UP`, the anonymous session reported public registration enabled, and signup redirected to Cognito with PKCE S256 and the expected HTTPS callback. The existing readiness route returned HTML. The code revision is local. |
