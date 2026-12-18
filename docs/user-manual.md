# Invariant user manual

Invariant checks whether a change breaks an API. A **fixture** describes a request and what matters in its response. A **baseline** is a set of known-good responses you have reviewed and approved. A **replay** sends the same pinned requests to the candidate API and compares the responses with that baseline.

[Try the Lamp Shop demo](#try-the-lamp-shop-demo) · [Read your results](#read-your-results) · [Test your own API](#test-your-own-api) · [Troubleshooting](#troubleshooting)

## Sign in

- **Hosted demo.** Use the current HTTPS URL supplied by the demo operator when the hosted beta is recreated. Choose **Create account** if you are new, verify your email, then sign in. Choose **Create workspace** to start your own project, or open an invitation link and sign in with the verified email that received it.
- **Local demo.** Follow the [local HTTPS and Kafka setup](../README.md#run-kafka-backed-execution-over-https) and start Vite as described there. Open <http://127.0.0.1:5173> and sign in with the generated local workspace key.

## Try the Lamp Shop demo

You need the repository on your machine, Python 3, and Java 21. Run the commands from the repository root. The two demo servers use synthetic data.

### 1. Start both versions of the API

Run each command in its own terminal and leave both running.

```sh
python3 demo/shop.py clean --port 8090
python3 demo/shop.py clean --port 8091
```

Port 8090 is your known-good API. Port 8091 is the candidate you will change later.

### 2. Create a project and add test cases

1. Open **Projects → New project**. Name it `Lamp Shop Demo`, keep the defaults, and choose **Save project**.
2. With the project selected, open **Test cases → Import JSON**. Choose [demo/fixtures.json](../demo/fixtures.json), preview the import, and import the three valid fixtures.
3. Open **Settings → Configure environments → New environment**. Create `Reference` with role **Known good**, then create `Candidate` with role **Candidate**. Enter `127.0.0.1` in **Allowed hosts** for both. Leave the optional base URL blank. The demo worker points each environment to the correct local port.

### 3. Start the agents

1. For the hosted demo, open **Settings → Manage agents**, download the JAR, and [verify its attestation](../demo/README.md#verify-the-agent). Save it as `demo/invariant-agent.jar`. For the local demo, use the JAR built by `./mvnw verify`.
2. Choose **Enroll agent** and select only the `Reference` environment. Run the reference command below in a new terminal and paste the one-time code when prompted. Repeat for `Candidate` in a separate terminal with its own code. Leave both workers running.

   **Hosted demo**

   ```sh
   python3 demo/worker.py reference --origin https://YOUR-DEMO-HOST
   python3 demo/worker.py candidate --origin https://YOUR-DEMO-HOST
   ```

   **Local demo** with the README's Java trust store settings exported in each worker terminal.

   ```sh
   python3 demo/worker.py reference --origin https://localhost:8443 --jar agent/target/invariant-agent-0.1.0-SNAPSHOT.jar
   python3 demo/worker.py candidate --origin https://localhost:8443 --jar agent/target/invariant-agent-0.1.0-SNAPSHOT.jar
   ```

### 4. Capture, approve, and replay

1. Choose **Baselines → Capture baseline** and select `Reference`. For **Known-good commit SHA**, use the output of `git rev-parse HEAD`. Enter `shop-1` for **Seed version**, `stdlib-1` for **Dependency version**, `demo-1` for **Settings version**, and `1` for **Concurrency**. Choose **Start capture**.
2. Check the captured responses and confirm that all three cases completed. Choose **Approve baseline**, enter a name and rationale, confirm the review, and submit the approval.
3. From that baseline, choose **New replay** and select `Candidate`. Use the same commit SHA for this demo because both servers are running the same checked-out code. Use the same testbed values and choose **Start replay**. Expect **PASS**.
4. To see a regression, stop the server on port 8091 with Ctrl+C and run `python3 demo/shop.py breaking --port 8091`. Leave the reference server and both workers running. Open the completed replay and choose **Replay again**. Check the candidate and baseline selections, then start the replay. Expect **FAIL** with a finding at `/active`. For a warning example, repeat with `warning` mode and look for `/priceCents`.

## Read your results

Open **Runs**, select your replay, then open a case to see the reference response, candidate response, differences, and attempts. On a completed run, **Export JSON** downloads the detailed report and **Export JUnit** downloads an XML report for CI tools.

| Verdict | Meaning |
| --- | --- |
| **PASS** | The required checks completed without a blocking difference. Review any warnings. |
| **FAIL** | A comparison found a blocking difference, such as a missing required field. |
| **ERROR** | Required execution failed. Open the case and check **Attempts** for the reason. |
| **INCONCLUSIVE** | The available evidence was insufficient to decide. Check the case details and testbed settings. |

## Test your own API

1. Start with one read-only endpoint in a test environment. Under **Test cases**, choose **New fixture** or import a fixture file. Specify the method and path and use **Validate fixture** before saving. The [fixture examples](formats/README.md) show how to require fields and tune comparisons.
2. Create your known-good and candidate environments. Allow the target hosts and [configure a Java worker](api/agent-contract.md#kafka-backed-worker) on a machine that can reach them. Keep target URLs, credentials, and secret values in the worker's local configuration or environment as appropriate. Use secret references in fixtures.
3. Seed both environments consistently. Capture and approve the known-good version, then replay the candidate using its actual commit SHA and comparable testbed settings. To adopt an intentional API change, capture and approve a new baseline after reviewing it.
4. For automation, follow the [GitHub Actions gate guide](part-5-deployment-guide.md#4-capture-a-known-good-fixture-and-issue-the-ci-credential). The gate passes on a terminal **PASS**.

## Troubleshooting

| Symptom | What to check |
| --- | --- |
| The hosted page is unavailable | Confirm the demo is running or use the local setup. |
| A project or menu is missing | Confirm the selected workspace and project. Workspace owners create projects and manage enrollments. |
| Enrollment fails | Check Java 21, the HTTPS origin and the certificate trust settings. Issue a new code bound to exactly one environment for each demo worker. |
| A capture or replay stays queued | In **Settings → Manage agents**, check that a worker for the selected environment is online. Keep its terminal open and confirm it can reach the target. For Lamp Shop, check the expected port on the worker's own machine. |
| **Approve baseline** is disabled | Wait for capture to finish and check for missing evidence on mandatory cases. Fix the target or worker and capture again if needed. |
| A case ends in **ERROR** | Open **Attempts** to check the reason and correlation ID. If a request may have modified data, check the target before sending it again. |
| You've forgotten your hosted password | Choose **Forgot your password?** on the hosted sign-in form and use the code sent to your verified inbox. |

## Finish the demo

In **Settings → Manage agents**, revoke the two demo agents. Stop both workers and both mock servers with Ctrl+C. If you ran Invariant locally, follow [Stop local services](../README.md#stop-local-services) to shut it down while keeping your database. Use a disposable workspace for hosted demo records because project deletion is unavailable.
