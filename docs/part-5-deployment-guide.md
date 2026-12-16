# Part 5 · AWS Free Plan pilot and release gate

This document records how the historical single-instance pilot was deployed. Its topology is not the v1.4 customer target, and the resources described below have been deleted. The target product is one shared customer service with public registration, tenant-isolated workspaces, and client-side agents; see the [hosted customer runbook](hosted-customer-runbook.md).

## Previous Sydney pilot state (historical)

On 15 December 2026, AWS stack `invariant-pilot` was deleted. Instance `i-09bde2f0529f35511` was terminated, its delete-on-termination encrypted volume was deleted, and Elastic IP `13.54.29.172` was released. The teardown inventory at the time found no running or stopped EC2 instances, EBS volumes or allocated Elastic IPs in `ap-southeast-2`. The replacement beta reused the stack name on 16 December 2026 with a new host and address. Use the [hosted customer runbook](hosted-customer-runbook.md) for the current endpoint and deployment.

## Recovery and teardown procedures for a future recreation

The procedures below describe a recreated pilot only. They do not work against the decommissioned stack or instance above. The currently retained S3 backup must first be downloaded/restored into a newly provisioned database as part of a separately reviewed recovery.

Open the operator tunnel from a workstation with the AWS CLI profile `invariant` and the Session Manager plugin. If the tunnel is already open, use the existing local address.

```sh
aws ssm start-session --profile invariant --region ap-southeast-2 \
  --target i-09bde2f0529f35511 --document-name AWS-StartPortForwardingSession \
  --parameters '{"portNumber":["8081"],"localPortNumber":["18081"]}'
```

Open [the private UI](http://127.0.0.1:18081) and sign in with the pilot workspace key. On the original operator workstation the key is in `$HOME/.local/share/invariant/pilot/workspace-key`. On another workstation, use an authorized SSM shell and read the key from `/opt/invariant/.env` on the host. Keep it in private storage.

Historically, the GitHub pilot used an approved baseline and candidate. The workflow and token are not currently connected to a live control plane. Treat the [Invariant release gate](https://github.com/parthivkola/invariant/actions/workflows/invariant-gate.yml) instructions below as a template for a recreated environment; create fresh credentials and a baseline after deployment.

## 1. Create the project and verify eligibility

Choose the **Free Plan** and enable multi-factor authentication on your sign-in. In AWS Settings, check **Billing** for the project plan and remaining credits. Confirm the selected Region under **View all projects → Overview → Additional Info → Region**. AWS documents USD 100 in initial credits, up to USD 100 in additional activity credits, and a Free Plan ending after six months or when the credits are exhausted. Eligibility depends on your account. AWS lists `t3.small` as eligible for newer accounts. Select it only if the EC2 launch screen shows that eligibility in your chosen region. A 2 GiB burstable host with the included Java/Kafka heap settings is a starting point for this pilot. Review memory and credit use during the demo before deciding how long to leave it running. [Free Plan limits](https://docs.aws.amazon.com/awsaccountbilling/latest/aboutv2/free-tier.html) · [EC2 eligible types](https://docs.aws.amazon.com/AWSEC2/latest/UserGuide/ec2-free-tier-usage.html)

Use a test subdomain you already control, or use the EC2 public IPv4 directly. Caddy requests the Let’s Encrypt short-lived profile, which issues IP certificates without a domain. The configured default TLS server name also lets clients that omit server name indication select that certificate. If the address changes after a stop/start, update `INVARIANT_PUBLIC_HOST` on EC2, recreate the edge service, wait for its replacement certificate, and update the GitHub variable before another run. [Let’s Encrypt IP certificates](https://letsencrypt.org/2026/01/15/6day-and-ip-general-availability) Check account availability and pricing before adding DNS hosting, public addresses or storage. The configuration needs one instance, an encrypted Elastic Block Store (EBS) volume, its public address, and optionally temporary private object storage to transfer the build. No load balancer, managed data services or NAT gateway is needed for this topology. GitHub Actions usage is separate. Check the AWS credit balance and any cost estimate before creating resources. [AWS EC2 estimates](https://docs.aws.amazon.com/pricing-calculator/latest/userguide/ec2-estimates.html) · [GitHub Actions billing](https://docs.github.com/en/actions/concepts/billing-and-usage)

## 2. Launch and connect

In the AWS Console, launch one **official Ubuntu Server 24.04 LTS x86_64** instance on an eligible `t3.small` or equivalent. Choose a subnet with public connectivity for the HTTPS edge and outbound HTTPS for SSM. Start with one encrypted 20 GiB gp3 root volume for the demo. Verify the volume's delete-on-termination setting and keep a backup off-host before termination. For a `t3` pilot, use Standard CPU credits to avoid Unlimited surplus-credit charges on a paid account. Attach an EC2 instance role with `AmazonSSMManagedInstanceCore`. Allow inbound 443 and 80 for Caddy's certificate issuance and redirects. Leave SSH, backend, database and broker ports closed to public traffic. Verify Session Manager connects before proceeding. [SSM Agent availability](https://docs.aws.amazon.com/systems-manager/latest/userguide/ami-preinstalled-agent.html) · [Session Manager prerequisites](https://docs.aws.amazon.com/systems-manager/latest/userguide/session-manager-prerequisites.html) · [Security group rules](https://docs.aws.amazon.com/AWSEC2/latest/UserGuide/security-group-rules-reference.html) · [CPU credit modes](https://docs.aws.amazon.com/AWSEC2/latest/UserGuide/burstable-performance-instances-how-to.html)

Record the instance’s public IPv4 address. If you use a domain, point its DNS record at that address. A dynamically assigned public IPv4 address can change on stop/start. Note your region and instance ID. Install the AWS CLI and Session Manager plugin on the operator workstation for the tunnel.

### Reproduce the infrastructure with CloudFormation

The [stack template](../deployment/ec2/stack.json) contains the instance, encrypted disk, security group, SSM instance role and a private S3 transfer bucket. The current beta also uses this single-instance template. The live stack's outputs refer to the replacement resources. Verify parameter IDs in the selected Region before creating a stack, and review the PRD v1.4 hosted requirements.

```sh
aws cloudformation deploy --profile invariant --region ap-southeast-2 \
  --stack-name invariant-pilot --template-file deployment/ec2/stack.json \
  --capabilities CAPABILITY_IAM \
  --parameter-overrides VpcId="$vpc_id" SubnetId="$subnet_id" ImageId="$ubuntu_ami_id"
```

The role lets EC2 register with Systems Manager. The transfer bucket blocks public access, encrypts objects using Amazon S3 managed keys, and expires objects under `staging/` after one day. Store any backup you want to keep elsewhere before lifecycle expiration.

## 3. Build and install the application

**Workstation, repository root.** Build and bundle files. Record the exact Git commit and bundle checksum when deploying a committed version.

```sh
./mvnw -B verify
npm --prefix frontend ci
npm --prefix frontend run build
tar -czf /tmp/invariant-pilot.tar.gz compose.yaml deployment/ec2 frontend/dist \
  backend/target/invariant-backend-0.1.0-SNAPSHOT.jar
sha256sum /tmp/invariant-pilot.tar.gz
```

Transfer the bundle using an approved private path. For example, upload to a private S3 bucket under your account and create a short-lived presigned GET URL using `aws s3 presign s3://YOUR_PRIVATE_BUCKET/invariant-pilot.tar.gz --expires-in 600`. Fetch it in the SSM shell using `curl -fL "$bundle_url" -o /tmp/invariant-pilot.tar.gz`. Keep the URL private and compare the checksum on EC2. Remove the temporary S3 object after the transfer if it is disposable.

**EC2 Session Manager shell.** Install runtime dependencies, then unpack and configure.

```sh
sudo apt-get update
sudo apt-get install -y docker.io docker-compose-v2 openjdk-21-jre-headless openssl
sudo systemctl enable --now docker
getent passwd invariant >/dev/null || sudo useradd --system --no-create-home --shell /usr/sbin/nologin invariant
sudo install -d -m 0755 /opt/invariant /opt/invariant/backend /opt/invariant/backend/target
sudo tar --no-same-owner -xzf /tmp/invariant-pilot.tar.gz -C /opt/invariant
sudo chmod 0755 /opt/invariant/backend /opt/invariant/backend/target
sudo chmod 0644 /opt/invariant/backend/target/invariant-backend-0.1.0-SNAPSHOT.jar
sudo -u invariant test -r /opt/invariant/backend/target/invariant-backend-0.1.0-SNAPSHOT.jar
cd /opt/invariant
if ! sudo test -f .env; then sudo install -m 0600 deployment/ec2/env.example .env; fi
sudoedit .env
```

In `.env`, set `INVARIANT_PUBLIC_HOST` to the public IPv4 address or DNS hostname without a scheme. Set unique values for `INVARIANT_DB_PASSWORD` and `INVARIANT_LOCAL_WORKSPACE_KEY` using separate outputs from `openssl rand -hex 24`. Keep the workspace key in your password manager for operator sign-in. The systemd manager reads the protected environment file. To enable project-owned diagnosis credentials, set a stable `INVARIANT_LLM_ENCRYPTION_KEY` (32 random bytes encoded as Base64) and add only approved provider hostnames to `INVARIANT_LLM_ALLOWED_HOSTS`. Do not regenerate the encryption key while PostgreSQL contains encrypted provider credentials.

```sh
cd /opt/invariant
sudo docker compose -f compose.yaml -f deployment/ec2/compose.yaml \
  --profile messaging up -d --wait postgres kafka edge
sudo install -m 0644 deployment/ec2/invariant.service /etc/systemd/system/invariant.service
sudo systemctl daemon-reload
sudo systemctl enable --now invariant
sudo journalctl -u invariant -n 80 --no-pager
```

PostgreSQL and Kafka ports are published only to loopback for the backend JVM. Kafka and Caddy have named volumes alongside the PostgreSQL volume. Redis can remain disabled on the first run. If required later, start it explicitly and enable `INVARIANT_EXECUTION_REDIS_ENABLED`. Check the EC2 security group as well as the process listeners. Caddy terminates Transport Layer Security (TLS) and proxies HTTPS indication to Spring over loopback. [Caddy certificates](https://caddyserver.com/docs/automatic-https)

**Workstation.** Replace the example site name with your public IPv4 address or domain. Replace the example instance ID. Health should return UP. Public workspace login should return 404.

```sh
curl -fsS https://invariant.example.com/actuator/health
curl -sS -o /dev/null -w '%{http_code}\n' -X POST https://invariant.example.com/api/v1/local-session
aws ssm start-session --profile invariant --region ap-southeast-2 \
  --target i-REPLACE_ME --document-name AWS-StartPortForwardingSession \
  --parameters '{"portNumber":["8081"],"localPortNumber":["18081"]}'
```

Keep the session open and open `http://127.0.0.1:18081` in the browser. The local UI connection is carried inside the authenticated SSM tunnel. Sign in using the workspace key configured on EC2. The public edge denies the React login and workspace API paths. [SSM port forwarding](https://docs.aws.amazon.com/systems-manager/latest/userguide/getting-started-specify-session-document.html)

## 4. Capture a known-good fixture and issue the CI credential

1. In the tunneled UI create a project with known-good and candidate environments. In both environments enter `127.0.0.1` as an allowed host and `INVARIANT_DEMO_AUTH` as a secret reference.
2. Add this mandatory fixture. The named secret resolves on the machine that runs the agent.

   ```json
   {
     "name": "Health contract",
     "request": {
       "method": "GET",
       "path": "/health",
       "headers": {"authorization": {"secretRef": "INVARIANT_DEMO_AUTH"}}
     },
     "schema": {"type": "object", "required": ["active"], "properties": {"active": {"type": "boolean"}}}
   }
   ```

3. On the workstation, start the known-good target from the repository root. Use a local synthetic secret and place the same value in the worker shell.

   ```sh
   export INVARIANT_DEMO_AUTH="Bearer $(openssl rand -hex 24)"
   python3 scripts/ci-replay.py --serve-reference
   ```

4. With the known-good environment UUID, create `targets.json` outside the repository and replace `KNOWN_ENVIRONMENT_UUID`. Save the target secret separately in the worker's environment.

   ```json
   {"targets":{"KNOWN_ENVIRONMENT_UUID":{
     "baseUrl":"http://127.0.0.1:8089","allowPrivate":true,
     "testbed":{"seedVersion":"gate-1","dependencyVersion":"demo-1","settingsVersion":"demo-1"}
   }}}
   ```

5. In Settings → Client agents create a project enrollment for the known-good environment. In a second workstation shell set `INVARIANT_ENROLLMENT_CREDENTIAL` to that enrollment, `INVARIANT_DEMO_AUTH` to the same complete header used by the target, and use the actual environment ID. Use a private temporary directory for the journal. Copy the agent credential privately from the enroll output into `INVARIANT_AGENT_CREDENTIAL` in that shell.

   ```sh
   export INVARIANT_BACKEND_URL=https://invariant.example.com
   agent_jar=agent/target/invariant-agent-0.1.0-SNAPSHOT.jar
   journal_dir=$(mktemp -d)
   java -jar "$agent_jar" enroll "$INVARIANT_BACKEND_URL"
   unset INVARIANT_ENROLLMENT_CREDENTIAL
   java -jar "$agent_jar" work "$INVARIANT_BACKEND_URL" "$known_environment_id" "$mapping_path" \
     "$journal_dir/result.json"
   ```

6. Capture with the full Git commit SHA for reference, seed `gate-1`, dependency `demo-1`, settings `demo-1` and concurrency 1. Review the body and approve with a rationale. Record the approved baseline ID and candidate environment ID.
7. Issue the short-lived CI credential using the tunneled member API. In a workstation shell with the tunnel active, export the local workspace key and set the project ID. The GitHub CLI must be signed in with permission to manage the repository secret. For a new token, leave `old_token_id` unset. For rotation, set it to the token ID returned by the member token list or the previous issuance.

   ```sh
   (
     set -euo pipefail
     umask 077
     operator=http://127.0.0.1:18081/api/v1
     repo=parthivkola/invariant
     credentials=$(mktemp -d)
     trap 'rm -r -- "$credentials"' EXIT
     csrf=$(printf '%s' "$INVARIANT_LOCAL_WORKSPACE_KEY" | jq -Rs '{key:.}' |
       curl -fsS -c "$credentials/cookies" -H 'Content-Type: application/json' \
         --data-binary @- "$operator/local-session" | jq -er .csrfToken)
     jq -n --arg expiry "$(date -u -d '24 hours' +%FT%TZ)" --arg old "${old_token_id:-}" \
       '{name:"GitHub demo",scopes:["runs:submit","runs:read","agents:bootstrap"],expiresAt:$expiry}
        + (if $old != "" then {replacesTokenId:$old} else {} end)' |
       curl -fsS -b "$credentials/cookies" -H "X-CSRF-Token: $csrf" \
         -H 'Content-Type: application/json' --data-binary @- "$operator/projects/$project_id/ci-tokens" \
         > "$credentials/token.json"
     jq -er .credential "$credentials/token.json" | gh secret set INVARIANT_CI_TOKEN --repo "$repo"
     jq '{id:.token.id,expiresAt:.token.expiresAt}' "$credentials/token.json"
   )
   ```

   Save the replacement ID and verify a gate run. Then use the same sign-in flow and `POST /api/v1/ci-tokens/{tokenId}/revoke` with the cookie and CSRF header to revoke the previous token. Rotation with `replacesTokenId` preserves the CI identity and ownership of its runs. Replacing the GitHub secret alone leaves the old token active until revocation or expiry.

## 5. Run the GitHub Actions workflow

Push the reviewed Part 5 changes to your repository's default branch. In GitHub **Settings → Secrets and variables → Actions**, create the secret `INVARIANT_CI_TOKEN` and variables `INVARIANT_BACKEND_URL`, `INVARIANT_BASELINE_ID` and `INVARIANT_CANDIDATE_ID`. Set `INVARIANT_BACKEND_URL` to the public origin without `/api/v1`, `INVARIANT_BASELINE_ID` to the approved snapshot ID, and `INVARIANT_CANDIDATE_ID` to the candidate environment ID. Run **Actions → Invariant release gate → Run workflow** on a trusted revision. Keep repository/workflow access limited to code trusted with its CI secret. [GitHub Actions secure use](https://docs.github.com/en/actions/reference/security/secure-use)

- Choose **clean / start**. The runner starts and seeds the candidate on a random loopback port, submits the pinned replay, starts the scoped worker, and passes only on a terminal PASS. Check the JSON and JUnit XML artifact.
- Choose **breaking / start** on a different trusted commit. The synthetic candidate omits `active`. Expect FAIL at `/active`, a failed workflow and both reports. The two seed modes exercise opposite gate outcomes using the demo target; record the commit SHA and run URL for each.
- Choose **clean / unavailable** to omit the worker. Expect ERROR or gate timeout. An actual timeout can occur without downloadable reports when no terminal run exists.
- Verify the credential canary. The target requires the header and echoes its value in a protected cookie. The gate checks both reports for the canary. Use the private operator views and GitHub logs to inspect the demo evidence without printing secrets.

The signed agent release calls the gate on the tagged commit with the clean seed and a real worker. The publishing job requires both a successful gate job and its explicit terminal `PASS` output. A failure, timeout, cancellation, or missing output cannot publish. Start the Sydney beta and configure a valid CI token before tagging a release.

## 6. Recovery and teardown

Use `sudo journalctl -u invariant -n 100` and the deployment Compose command with `logs --tail 80 postgres kafka edge`. For a queued run, inspect broker readiness, authorization, scope, heartbeat and lease deadline. Check both the public HTTPS health endpoint and the loopback Spring health endpoint. If agents get `HTTPS_REQUIRED` through Caddy, inspect trusted forwarded-scheme processing. TLS alerts with a valid IP certificate can mean the client omitted server name indication. Check Caddy’s `default_sni` and the configured current public IP. A healthy edge that returns 502 indicates the loopback backend has not started or is unreachable. Check the Spring journal and confirm the service user can traverse the bundle directories and read its JAR. The small burstable instance can take more than a minute for its first Java startup. Wait for startup logs and health before diagnosing a replay.

Back up from `/opt/invariant` and copy the dump off-host. To verify the dump, restore into a **different** scratch database and inspect Flyway history and the pinned reference before disposing of it. The commands below assume the default user and database. To restore operational service, pause the gate and start a fresh stack with its own Kafka topic and group. Restore the database before starting the backend, and verify the application/migration version matches the backup. PostgreSQL preserves the approved snapshots and terminal verdicts. A fresh Kafka topic does not contain old messages. Submit fresh runs after recovery rather than assuming previously active jobs were redelivered.

```sh
sudo docker compose -f compose.yaml -f deployment/ec2/compose.yaml \
  exec -T postgres pg_dump -U invariant -d invariant -Fc > invariant-pilot.dump
sudo docker compose -f compose.yaml -f deployment/ec2/compose.yaml \
  exec -T postgres createdb -U invariant invariant_restore
sudo docker compose -f compose.yaml -f deployment/ec2/compose.yaml \
  exec -T postgres pg_restore --exit-on-error -U invariant -d invariant_restore < invariant-pilot.dump
```

For a future recreated pilot, pause a completed demo by disabling the workflow or removing its credential, revoking staging credentials, and closing the operator tunnel. On that new host, `sudo systemctl stop invariant` and `sudo docker compose -f compose.yaml -f deployment/ec2/compose.yaml --profile messaging down` from `/opt/invariant` stop services while retaining named volumes. Stop the EC2 instance to stop compute usage; the disk still incurs storage charges. If the recreated host uses an automatically assigned public IPv4, check its address after each start and update `.env`, Caddy and GitHub configuration if it changed.

For **permanent teardown**, verify the backup off-host first. The pilot's root volume deletes with the instance. Check the transfer bucket with `aws s3 ls "s3://$release_bucket/staging/" --profile invariant --region ap-southeast-2` and remove the identified temporary objects, or wait for their lifecycle expiration. CloudFormation cannot delete a nonempty transfer bucket. Delete the `invariant-pilot` stack in the selected Region to remove the managed EC2 instance, security group, instance profile, IAM role, and bucket. Then verify the stack reached `DELETE_COMPLETE`, remove any DNS records or separately created backups you no longer need, and check remaining credits in AWS Settings. [EC2 lifecycle and charges](https://docs.aws.amazon.com/AWSEC2/latest/UserGuide/ec2-instance-lifecycle.html)


## Staging verification record

The local pilot was tested with real PostgreSQL, Kafka, Caddy HTTPS and the Java worker using a temporary certificate and isolated data. The public edge rejected workspace sign-in, and the local operator could create, capture and approve. Scoped CI listing, project/run restrictions, key reuse after token rotation and revocation passed. The runner produced PASS for the clean seed and FAIL at `/active` for the breaking seed, with redacted JSON and JUnit files in both cases. A separate PostgreSQL restore contained the approved baseline and both terminal replays. Live Sydney staging used one `t3.small` instance in Standard mode. Let’s Encrypt issued the IP certificate. External connection checks reached 80 and 443 only, and the public login path returned 404. Both Flyway migrations applied and Systems Manager forwarded the private UI. A production-format PostgreSQL dump was restored to a disposable database on the host and a checksum-matched copy was saved off-host. The restore contained the approved baseline, the clean and breaking terminal runs, and both CI worker revocations.

| GitHub Actions run | Hosted outcome |
| --- | --- |
| [Clean seeded candidate](https://github.com/parthivkola/invariant/actions/runs/49490795145) | PASS, JSON and JUnit XML downloaded and checked. |
| [Breaking seeded candidate](https://github.com/parthivkola/invariant/actions/runs/49490802596) | FAIL at `/active`, JSON and JUnit XML still uploaded and checked. |
| [Unavailable worker](https://github.com/parthivkola/invariant/actions/runs/49490809913) | ERROR at the 15-minute deadline with zero attempts. The gate failed and uploaded both reports. JUnit recorded one error. |

The pilot passed its historical hosted acceptance, then was decommissioned at the operator's request. The previous health check used `52.62.163.180`; the older SSM instance ID was `i-09bde2f0529f35511`. Those identifiers no longer represent active resources. The staging GitHub CI credential was temporary and its expiry date has passed. A verified PostgreSQL dump was copied to the retained S3 bucket at `s3://invariant-pilot-releasebucket-fo7tootaz4pn/recovery/verified-postgres-backup-2026-12-15.dump`. The retained recovery bucket and `invariant-customers` Cognito stack are separate from the deleted pilot stack. AWS denied Kafka inventory under an explicit service-control policy, so the teardown did not independently verify Kafka. The old USD 25/month estimate described a hypothetical always-on pilot and is not a current bill estimate. Check AWS Settings → Billing for actual charges and the remaining retained resources.

## Current Sydney beta verification

On 16 December 2026 the GitHub-hosted gate was reconnected to the replacement Sydney beta. A Java agent captured the authenticated `/health` reference in the dedicated `FR-08 Sydney release gate` project. The three runs used its approved baseline, candidate environment and a scoped CI token.

| GitHub Actions run | Candidate commit | Result |
| --- | --- | --- |
| [Clean seed](https://github.com/parthivkola/invariant/actions/runs/49784062275) | `93b5cf0` | Terminal PASS; the workflow succeeded. |
| [Breaking seed](https://github.com/parthivkola/invariant/actions/runs/49784069859) | `9ac7956` | Terminal FAIL at `/active`; the workflow failed. |
| [Unavailable worker](https://github.com/parthivkola/invariant/actions/runs/49784076634) | `93b5cf0` | Terminal ERROR at the normal 15-minute deadline, zero attempts; the workflow failed. |

Both JSON and JUnit artifacts were downloaded and checked for each run. The two candidate commits used distinct trusted refs and the synthetic seed modes, not an external application deployment. The release workflow requires explicit terminal PASS before publishing; no new tag or release was created during acceptance. The acceptance credential expires on 17 December 2026 at 11:17 UTC. Start the beta and rotate it before the next release.
