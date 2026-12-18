# Lamp Shop demo

This is an optional, synthetic demo for a fresh Invariant workspace. It does not create a project automatically. Importing `fixtures.json` uses the regular fixture preview and commit flow. It contains three fixtures: `/health`, `/products/desk-lamp`, and `/orders/demo-100`.

## Current availability

Use the current HTTPS address supplied by the demo operator after the Sydney beta is recreated. The previous server and IP were retired on 18 December 2026. Run the mock API and agent on your own machine. Supply the beta origin explicitly to both workers.

To try the project now, use the [local HTTPS and Kafka setup](../README.md#run-kafka-backed-execution-over-https) and start Vite as described there. Sign in with the local workspace key and skip account registration and workspace creation. Use `--origin https://localhost:8443 --jar agent/target/invariant-agent-0.1.0-SNAPSHOT.jar` for both workers and export the README's Java trust store settings in both worker terminals.

## Start the synthetic targets

From the repository root, use separate terminals:

```sh
python3 demo/shop.py clean --port 8090
python3 demo/shop.py warning --port 8091
```

The mock server listens only on `127.0.0.1`. The reference and candidate share the same fixture set. The candidate `warning` mode changes the lamp price; use `breaking` instead to remove the required `active` field, or `slow` to add a small response delay:

```sh
python3 demo/shop.py breaking --port 8091
```

## Import and replay

1. Register and verify a user, sign in, and choose **Create workspace**. An invitation is optional and only needed to join someone else's workspace.
2. Create a project named `Lamp Shop Demo`.
3. Open **Test Cases → Import JSON**, choose `demo/fixtures.json`, preview it, confirm the three valid rows, then import. This file is not the separate ten-row import-validation example.
4. Create reference and candidate environments for the project. Allow only `127.0.0.1` for this demo. Keep target URLs and credentials on the agent host.
5. Open **Settings → Manage agents**, download the published JAR, and [verify its attestation](#verify-the-agent) before running it.
6. Enroll an agent for the reference environment, then start the local worker in a terminal. Repeat for the candidate environment. The worker helper prompts for the one-time enrollment code without echoing it:

   ```sh
   python3 demo/worker.py reference --origin https://YOUR-DEMO-HOST
   python3 demo/worker.py candidate --origin https://YOUR-DEMO-HOST
   ```

   Replace the example origin with your running HTTPS origin. Java 21 and a locally downloaded signed agent JAR are required. Supply `--jar /path/to/invariant-agent.jar` if it is not at `demo/invariant-agent.jar`. Do not put enrollment or agent credentials in shell history or commit them.
7. Capture the reference using the Known good environment. Use a full Git commit SHA. Set seed version to `shop-1`, dependency version to `stdlib-1`, settings version to `demo-1`, and concurrency to `1`. Review and approve the completed capture. Start a replay against the Candidate environment with the same testbed settings.
8. With `clean`, expect a passing comparison. With `warning`, inspect the `/priceCents` finding. Restart the candidate as `breaking`, capture/approve a new known-good baseline only if the intended reference changed; otherwise replay against the existing baseline and expect a required-field failure at `/active`.
9. Revoke both temporary agents in Settings when finished. Use a disposable workspace for the demo because project deletion is unavailable. Stop both Python servers with Ctrl+C.

The `slow` mode is only a controlled-delay example. A latency verdict requires the project's documented repeated-sampling and opt-in settings; do not treat one slow response as a performance regression.

## Verify the agent

From the repository root, use Java 21 and a recent GitHub CLI. Save the site download as `demo/invariant-agent.jar`, or download it with the CLI:

```sh
gh release download agent-v0.1.0 --repo parthivkola/invariant \
  --pattern invariant-agent.jar --dir demo
gh attestation verify demo/invariant-agent.jar --repo parthivkola/invariant \
  --signer-workflow parthivkola/invariant/.github/workflows/agent-release.yml
java -jar demo/invariant-agent.jar --version
```

## Files

- `fixtures.json` contains the importable request, schema and comparison policy definitions.
- `shop.py` serves deterministic synthetic responses for the four scenario modes.
- `worker.py` enrolls one environment-scoped agent and starts it with a temporary local target mapping and journal.
- `smoke.py` imports the actual demo fixtures, captures and approves a baseline, and checks the clean, warning, and breaking cases with the real Java workers. Run `python3 demo/smoke.py` from the repository root after starting the local HTTPS and Kafka setup and exporting its environment variables. It needs ports 8090 and 8091 and creates a sample project in the selected local database.

The end-to-end smoke verified all three imported fixtures and replay outcomes locally and on the Sydney beta using a client-side agent. See the [hosted runbook](../docs/hosted-customer-runbook.md) for service prerequisites and [implementation status](../docs/implementation-status.md) for current availability.

On 16 December 2026, a fresh Sydney beta user downloaded and verified `agent-v0.1.0`, then completed the guided import, agent enrollment, baseline approval and clean replay. The follow-up replays returned PASS with a warning at `/priceCents` and FAIL at `/active`. All demo agents were revoked afterward. The demo project remains because project deletion is unavailable.
