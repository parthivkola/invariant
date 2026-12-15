# Hosted customer runbook

## Sydney beta

The invite-only beta uses the [public HTTPS origin](https://13.54.29.172) and stack `invariant-customers` in `ap-southeast-2`. Caddy uses a short-lived public IP certificate on the Elastic IP. On the instance, `invariant-beta.service` runs from `/opt/invariant-beta` and the `invariant-beta` Compose project owns its PostgreSQL and Kafka volumes. The earlier pilot's bundle and named volumes are separate. Keep the public address assigned on restart so Cognito's exact callback remains valid. Test health at `/actuator/health`.

The Cognito template defaults to operator-provisioned users. For a real invitation, use Cognito's email invitation to deliver a temporary password to the agreed recipient. Customers complete the password change at sign-in, then create a workspace or accept a workspace code. The hosted UI does not use the old local workspace key.

Deployment acceptance on 15 December 2026 used revision `9ac7956` and the published agent `0.1.0`. Two disposable Cognito users signed in and exercised workspace separation, invitation acceptance, and membership revocation. The released agent captured an API reachable only on the test machine. The CI runner script then produced the expected clean PASS and breaking FAIL against the live AWS service, with redacted JSON and JUnit reports. Temporary users and credentials were removed or revoked. A new GitHub-hosted evaluation needs the beta origin, baseline, candidate, and CI secret configured in the repository.

The hosted profile adds Cognito sign-in and workspace authorization to the shared control plane. Customers use the same HTTPS origin and run the agent on their own test network or GitHub runner. Existing projects stay in the private pilot workspace. Plan a separate database and unique Kafka topic/group for staging the hosted profile.

## Verify without AWS

From the repository root, with Docker, Java 21, Python 3 and OpenSSL installed:

```sh
./mvnw -pl backend -am package
python3 scripts/smoke-hosted-workspaces.py
npm --prefix frontend run build
```

The smoke script starts and removes a fresh PostgreSQL 17 container and starts a loopback backend. Its local provider signs test ID tokens with a temporary key. The script checks the callback and PKCE, distinct workspace owners, blocked project and nested-route access, invitation email matching, one-use redemption, revocation, and sign-out.

## Configure the production sign-in

1. Choose a stable public HTTPS origin. Run the Cognito user pool in the project's selected AWS Region. Create a confidential app client with OAuth authorization code, `openid` and `email` scopes, and verified email. Use the Cognito-hosted domain. Register exactly `https://<your-origin>/login/oauth2/code/cognito` as its callback. Invariant stores roles and membership in PostgreSQL. An identity pool is unnecessary because customers use the Invariant API.
2. Deploy the dedicated [Cognito template](../deployment/ec2/cognito.json) in `ap-southeast-2`. Use the stack outputs for its issuer and client ID, and take the generated app client secret from the Cognito console or an authorized API call without copying it into logs.

   ```sh
   aws cloudformation deploy --profile invariant --region ap-southeast-2 \
     --template-file deployment/ec2/cognito.json --stack-name invariant-customers \
     --parameter-overrides PublicOrigin=https://invariant.example.com LoginDomainPrefix=your-invariant-prefix
   ```

   Store `INVARIANT_OIDC_CLIENT_ID`, `INVARIANT_OIDC_CLIENT_SECRET` and `INVARIANT_OIDC_ISSUER` in the protected server environment. The issuer points to the user pool rather than the hosted sign-in domain. Keep a separate pool and callback for live staging.
3. Build the React bundle. Once a signed release exists, set `VITE_INVARIANT_AGENT_RELEASES` to the repository's release page during the build to show the download link under **Settings → Client agents**.
4. Set `SPRING_PROFILES_ACTIVE=hosted`, `SERVER_FORWARD_HEADERS_STRATEGY=framework` and `INVARIANT_EDGE_CONFIG=Caddyfile.hosted` together. Use the existing EC2 Compose override and service unit. PostgreSQL, Kafka and optional Redis stay on private listeners. Run the application on loopback behind Caddy, which supplies HTTPS forwarding headers. The default edge configuration still serves the private pilot.
5. On a staging copy, sign in as two real Cognito users, check cross-workspace denials for browser and scoped credentials, and replay a private target with the released agent. Confirm logout, revocation, health, backup restore and a failing CI gate before opening public access.

See [Cognito app client configuration](https://docs.aws.amazon.com/cognito/latest/developerguide/user-pool-settings-client-apps.html) and the [pilot recovery and rollback process](part-5-deployment-guide.md#6-recovery-and-teardown).

## Customer and agent onboarding

An authenticated user with verified email can create one workspace. An owner can issue a 24-hour invitation under **Settings**, share the code privately, and revoke member access. The recipient signs in with the invited email and enters the code in the workspace picker. A member can work on existing projects, subject to the server's role checks. Owners control project settings, agent enrollment and revocation, and CI credentials.

The first [agent release](https://github.com/parthivkola/invariant/releases/tag/agent-v0.1.0) is available. Releases use a versioned Git tag and an artifact attestation generated by the `Publish signed agent` workflow. Restrict release tags and workflow changes to maintainers. Tag the reviewed release commit as `agent-vX.Y.Z`. The workflow sets the Maven version in its own checkout. Review and test the build before publishing. Download `invariant-agent.jar` from that release and verify its provenance before executing it:

```sh
gh attestation verify invariant-agent.jar --repo parthivkola/invariant \
  --signer-workflow parthivkola/invariant/.github/workflows/agent-release.yml
java -jar invariant-agent.jar --version
```

Release downloads and attestation verification require access to the publishing repository. Check GitHub's plan requirements before selecting a private release repository. The GitHub release gate accepts an optional `agent_release` tag, downloads the exact agent, and checks its attestation before using it. For a local installation, [enroll and start the worker](api/agent-contract.md#kafka-backed-worker) on Java 21 next to the customer target. Allow outbound HTTPS to Invariant and access to the approved target, target secret references and private journal. Use a standard OS account. Customers do not need AWS credentials or command-line access to Invariant's infrastructure.

See [GitHub artifact attestations](https://docs.github.com/en/actions/how-tos/secure-your-work/use-artifact-attestations/use-artifact-attestations).

## Cost boundaries

Begin with one shared control plane. Keep target work on customer and CI compute, use the hosted Cognito domain, retain an encrypted disk and backup, and leave Redis off until measurements justify it. The hosted profile clears expired ordinary run evidence and older import previews while preserving baseline snapshots and stable result IDs. It limits each workspace to 10 projects, 3 simultaneous runs, 500 cases per run and 10 active task leases. Local pilot quotas remain unchanged. Watch active users, EC2, EBS, IPv4, backups, logs and transfers. Configure spend alerts before public access and check current prices in the selected Region. A spend alert is notification rather than a hard cutoff.

The repository includes the hosted profile and release automation. The Cognito template retains the identity directory on stack deletion. For a disposable environment, remove the retained pool separately after confirming it has no users or identities to preserve. Keep live Cognito acceptance, GitHub-hosted gate credentials, and operational recovery checks in the rollout checklist before widening access.

See [Cognito pricing](https://aws.amazon.com/cognito/pricing/) and the [pilot deployment cost and recovery guide](part-5-deployment-guide.md).
