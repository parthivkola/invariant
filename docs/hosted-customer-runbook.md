# Hosted customer runbook

**18 December 2026 update:** The hosted compute stack, disk, reserved IPv4, S3 buckets, and CloudWatch alarms were retired after the final database checkpoint was restored and the configuration archived privately. The Cognito identity directory is retained. A future hosted demo requires recreation and a new HTTPS URL. The former IP has been released. The deployment descriptions below record historical acceptance.

## Hosted service status

The former Sydney beta was recreated on 16 December 2026. It runs on EC2 instance `i-04f8391dfcfe01854` in stack `invariant-pilot` in `ap-southeast-2`. The reserved IPv4 allocation is `eipalloc-05dc193aff5f794b1`. The replacement uses the retained `invariant-customers` Cognito user pool, with public registration enabled and an updated HTTPS callback. The database starts empty. The earlier pilot's verified backup remains under `recovery/verified-postgres-backup-2026-12-15.dump` in the old transfer bucket. The previous IP has been released.

The installer runs through an authenticated Systems Manager session and checks the build bundle hash before unpacking. It reads the build bundle and protected environment from the private transfer bucket using a temporary, narrowly scoped instance policy. Both staging objects and that policy were removed after startup. PostgreSQL and Kafka listen on loopback. Redis is disabled. The live health check at `/actuator/health` returned JSON with `UP`. The revised checkout also routes `/actuator/health/liveness` and `/actuator/health/readiness` through Caddy and checks PostgreSQL in readiness. Verify both return JSON after deployment. [Installer](../deployment/ec2/install-hosted.sh) · [Audit verification](prd-project-audit.md#verification-in-this-review)

The live signup page loaded over HTTPS. Two temporary, preverified users passed Cognito sign-in, first workspace creation and cross-workspace denial. A client-side Java agent then captured and approved the three Lamp Shop fixtures and replayed the clean, warning and breaking candidates against the Sydney control plane. On revision `4f72696`, a fresh tester reported receiving both the signup and password reset emails and keeping owner access to the same workspace after signing back in.

For a pause, stop the EC2 instance and keep the reserved IP attached so the Cognito callback survives. Disk and reserved IPv4 charges can continue. For teardown, verify a current database backup, remove the `invariant-pilot` stack and release its separately allocated IP. Keep the Cognito stack only if retaining the customer identities. Check [AWS Settings](https://settings.aws.com/) for the project's credits and spend.

The replacement database backup is in `s3://invariant-pilot-releasebucket-mcubs7u5vuxv/recovery/invariant-v14-2026-12-16.dump`. An independent PostgreSQL 17 restore recovered one approved baseline, two PASS replays and one FAIL replay. The temporary backup write permission was removed. If retaining the nonempty backup bucket during teardown, use CloudFormation's retain-resource cleanup if stack deletion fails for the bucket. Keep the deployment's LLM encryption key separately if any project saves provider credentials.

Before teardown, revision `9ac7956` and agent `0.1.0` passed historical live acceptance for Cognito sign-in, two-workspace separation, invitation acceptance/revocation and private-target replay, plus CI PASS/FAIL reports. These results do not prove that the current checkout or a future deployment is live. Treat this runbook as a redeployment guide. Do not use the old IP URL.

The hosted profile adds Cognito sign-in and workspace authorization to the shared control plane. Customers use the same HTTPS origin and run the agent on their own test network or GitHub runner. A replacement deployment must restore the retained database backup deliberately and isolate staging data from customer workspaces. No production service currently owns these resources.

## Verify without AWS

From the repository root, with Docker, Java 21, Python 3 and OpenSSL installed:

```sh
./mvnw -pl backend -am package
python3 scripts/smoke-hosted-workspaces.py
npm --prefix frontend run build
```

The smoke script starts a loopback backend and a disposable Compose project with PostgreSQL 17, Kafka, and Redis. Its local provider signs test ID tokens with a temporary key. The script checks readiness, the callback and PKCE, denial of unverified email, and invitations and revocation. Two workspace owners then exercise import receipts, independent capture and replay, agent lease retries, CI exports, review and evidence access, pagination, and retention. The script removes its test containers and volumes afterward. [FR-00 tenant-isolation results](prd-project-audit.md#fr-00-tenant-isolation)

## Verify signup and owner account recovery

1. Open the running former Sydney beta in a private window. Choose **Create account** and use an unused address in an inbox you control.
2. Confirm that Cognito prompts for the email code. Enter it in the browser, finish signing in, create a test workspace, and verify that you see the empty project view as owner.
3. Sign out. From **Sign in**, choose **Forgot your password?** on the Cognito form. Use the reset code from the same inbox and set a new password.
4. Sign in with the new password. Confirm that the same workspace opens and the owner controls are available. This checks that password recovery preserves the Cognito subject linked to the owner.

Record which steps passed and any visible error. Keep email addresses, passwords, verification codes and reset codes out of the acceptance log.

## Verify two hosted workspaces

Workspace owners can open **Settings → Workspace members** as soon as they create a workspace. The invitation controls are available with an empty project list.

1. In separate browser profiles, sign in with the first owner and register a second account with a different verified email. Create one workspace and one recognizable test project per owner.
2. Confirm each workspace shows only its own project. While signed in as the second owner, open the first workspace’s project URL and verify that its details are unavailable.
3. From the first workspace's Settings, invite the second account. Open the invitation in the second account’s browser. Accept it and verify that the first workspace now appears with member access. Switch back to the second account’s own workspace and confirm it still has owner controls there.
4. Revoke the second account’s membership from the first workspace. Refresh the second account’s first-workspace tab and verify that it loses access. Confirm it still has access to its own workspace.

## Configure the production sign-in

1. Choose a stable public HTTPS origin. Run the Cognito user pool in the project's selected AWS Region. Create a confidential app client with OAuth authorization code, `openid` and `email` scopes, and verified email. Use the Cognito-hosted domain. Register exactly `https://<your-origin>/login/oauth2/code/cognito` as its callback. Invariant stores roles and membership in PostgreSQL. An identity pool is unnecessary because customers use the Invariant API. For the documented public-registration requirement, deploy the Cognito template with `InvitationOnly=false` and set `INVARIANT_PUBLIC_REGISTRATION=true` in the hosted backend. Both default to closed. Enable the two settings together in staging to exercise signup. Keep email verification on. The configuration change alone is not launch approval: first pass live signup, workspace isolation, rate-limit/abuse and recovery checks.
2. Deploy the dedicated [Cognito template](../deployment/ec2/cognito.json) in `ap-southeast-2`. Use the stack outputs for its issuer and client ID, and take the generated app client secret from the Cognito console or an authorized API call without copying it into logs.

   ```sh
   aws cloudformation deploy --profile invariant --region ap-southeast-2 \
     --template-file deployment/ec2/cognito.json --stack-name invariant-customers \
     --parameter-overrides PublicOrigin=https://invariant.example.com LoginDomainPrefix=your-invariant-prefix InvitationOnly=false
   ```

   Store `INVARIANT_OIDC_CLIENT_ID`, `INVARIANT_OIDC_CLIENT_SECRET` and `INVARIANT_OIDC_ISSUER` in the protected server environment. The issuer points to the user pool rather than the hosted sign-in domain. Keep a separate pool and callback for live staging. The template applies the Invariant palette through Cognito classic CSS. Check the credential screens on staging.
3. Build the React bundle. **Settings → Manage agents** provides the official agent download and verification instructions by default. Set `VITE_INVARIANT_AGENT_RELEASES` during the build only if you need to direct users to a different release location.
4. Set `SPRING_PROFILES_ACTIVE=hosted`, `SERVER_FORWARD_HEADERS_STRATEGY=framework` and `INVARIANT_EDGE_CONFIG=Caddyfile.hosted` together. Use the existing EC2 Compose override and service unit. PostgreSQL, Kafka and optional Redis stay on private listeners. Run the application on loopback behind Caddy, which supplies HTTPS forwarding headers. The default edge configuration still serves the private pilot.
5. Before inviting the public, validate the branded **Create account** and **Sign in** paths, email verification, password reset, first-workspace creation, and optional/contextual invitation acceptance. Use two newly self-registered users to check workspace isolation across browser and scoped credentials. Replay a private target with the released agent. Confirm logout, revocation, health, backup restore and a failing CI gate. Keep production registration disabled until staging acceptance passes.

See [Cognito app client configuration](https://docs.aws.amazon.com/cognito/latest/developerguide/user-pool-settings-client-apps.html) and the [pilot recovery and rollback process](part-5-deployment-guide.md#6-recovery-and-teardown).

## Customer and agent onboarding

If Cognito shows `Current status is CONFIRMED` on its confirmation screen, the account already exists and is confirmed. Return to the Invariant origin and choose **Sign in**. Cognito owns the confirmation page. Invariant resumes onboarding when Cognito returns a successful authorization callback.

Set `INVARIANT_OIDC_LOGOUT_RETURN_URI` to the exact public origin registered in the Cognito app client's allowed sign-out URLs. The sign-out action ends the app session and navigates through Cognito's logout page to clear its browser session. This lets the next sign-in ask for credentials again.

The intended first-use journey is: open Invariant's branded site, choose **Create account**, verify email, then create a workspace as its owner or follow an invitation link. Sign-in must not force every user to accept an invite. Keep manual invitation entry as a secondary “Have an invitation?” action. An owner can issue a 24-hour invitation under **Settings**, share it privately, and revoke member access. A member can work on existing projects, subject to the server's role checks. Owners control project settings, agent enrollment/revocation, and CI credentials. The app implements this entry flow and the local provider smoke exercises the signup redirect and callback. The current Sydney beta offers public registration.

For the synthetic first-project walkthrough, follow the [Lamp Shop demo guide](../demo/README.md). Import `demo/fixtures.json` through the normal preview/commit screen, then use the local mock service modes to demonstrate clean, value-warning and required-field failure behavior. For hosted replay, use the Sydney beta origin.

The first [agent release](https://github.com/parthivkola/invariant/releases/tag/agent-v0.1.0) is available. Releases use a versioned Git tag and an artifact attestation generated by the `Publish signed agent` workflow. Restrict release tags and workflow changes to maintainers. Tag the reviewed release commit as `agent-vX.Y.Z`. The workflow sets the Maven version in its own checkout. Review and test the build before publishing. Download `invariant-agent.jar` from that release and verify its provenance before executing it:

```sh
gh attestation verify invariant-agent.jar --repo parthivkola/invariant \
  --signer-workflow parthivkola/invariant/.github/workflows/agent-release.yml
java -jar invariant-agent.jar --version
```

Release downloads and attestation verification require access to the publishing repository. Check GitHub's plan requirements before selecting a private release repository. The GitHub release gate accepts an optional `agent_release` tag, downloads the exact agent, and checks its attestation before using it. For a local installation, [enroll and start the worker](api/agent-contract.md#kafka-backed-worker) on Java 21 next to the customer target. Allow outbound HTTPS to Invariant and access to the approved target, target secret references and private journal. Use a standard OS account. Customers do not need AWS credentials or command-line access to Invariant's infrastructure.

See [GitHub artifact attestations](https://docs.github.com/en/actions/how-tos/secure-your-work/use-artifact-attestations/use-artifact-attestations).

## Reconnect the GitHub release gate

Use a dedicated project and the gate's one-fixture reference setup in the [CI guide](part-5-deployment-guide.md#4-capture-a-known-good-fixture-and-issue-the-ci-credential). Use your hosted workspace session in the browser to configure it and issue a scoped CI token. The bundled gate candidate serves one authenticated `GET /health` with its own testbed versions. The three-fixture Lamp Shop baseline is for the manual demo.

Set `INVARIANT_BACKEND_URL=https://16.178.232.197`, `INVARIANT_BASELINE_ID` and `INVARIANT_CANDIDATE_ID` as GitHub Actions variables, and store the project-scoped token as the `INVARIANT_CI_TOKEN` secret. The current gate uses the `FR-08 Sydney release gate` project. [Hosted acceptance](part-5-deployment-guide.md#current-sydney-beta-verification) covers the clean, breaking and unavailable-worker runs. The acceptance token expires on 17 December 2026 at 11:17 UTC. Start the pilot and rotate the token before releasing again.

## Prepare the customer testbed

Use a deterministic seed and record the seed, dependency, settings and concurrency versions in both the baseline capture and replay. Have your CI workflow start the candidate, reset its data, and wait for readiness before invoking the Invariant gate. Use the same preparation on the known-good side. The Java agent reads target secrets locally. When tokens expire, refresh the secret from the customer secret store before starting the agent and restart the worker with the new value if needed. Keep mutation fixtures out of ordinary test runs unless the target can be reset and isolated. [Gate workflow and target setup](part-5-deployment-guide.md)

## Account and workspace recovery

Use Cognito password reset when the owner can access the verified inbox. An existing workspace owner can invite the user's replacement verified identity. If the sole owner permanently loses inbox access, document the report through a private support channel. Keep current authorization in place pending independently verified ownership and an approved, audited recovery process. An invitation to another workspace does not restore membership in the original workspace. The beta has exercised verified-inbox password reset. Sole-owner transfer and operator audit acceptance are open.

## Cost boundaries

The live Sydney beta's fixed infrastructure is estimated at USD 24.84 per 730-hour month before credits and variable charges. The [PRD and AWS audit](prd-project-audit.md#cost-analysis) records the rates, observed charges, credit balance and alternative operating costs.

Begin with one shared control plane. Keep target work on customer and CI compute, use the hosted Cognito domain, retain an encrypted disk and backup, and leave Redis off until measurements justify it. The hosted profile clears expired ordinary run evidence and older import previews while preserving baseline snapshots and stable result IDs. It limits each workspace to 10 projects, 3 simultaneous runs, 500 cases per run and 10 active task leases. Local pilot quotas remain unchanged. Watch active users, EC2, EBS, IPv4, backups, logs and transfers. Configure spend alerts before public access and check current prices in the selected Region. A spend alert is notification rather than a hard cutoff.

The repository includes the hosted profile and release automation. The Cognito template retains the identity directory on stack deletion. For a disposable environment, remove the retained pool separately after confirming it has no users or identities to preserve. Keep live Cognito acceptance, GitHub-hosted gate credentials, and operational recovery checks in the rollout checklist before widening access.

See [Cognito pricing](https://aws.amazon.com/cognito/pricing/) and the [pilot deployment cost and recovery guide](part-5-deployment-guide.md).
