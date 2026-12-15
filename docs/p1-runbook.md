# Repeated latency, diagnosis and release demo

The Part 6 build runs locally with the existing Spring, PostgreSQL, Kafka and Java agent setup. Install the current backend and agent together before using the new task phases. The Sydney pilot described in the [deployment guide](part-5-deployment-guide.md) still runs Part 5. The [release evaluation](release-evaluation.md) records what the local and hosted checks measured.

## Measure a fixture

1. Run the [local workspace](../README.md#run-the-local-workspace). Set up a known-good and a candidate environment and a read-only fixture. For work over HTTPS, start the [messaging runtime and agents](../README.md#run-kafka-backed-execution-over-https).
2. In **Capture baseline**, select **Measure latency on read-only fixtures**. Use equivalent seed, dependency and settings versions across both environments. For one worker on each side report concurrency 1. A supervised worker pool should record its actual operating width in its local target mappings and use that width in the capture and replay testbed.
3. Review the captured reference and approve it explicitly. Start a replay with the same testbed conditions and measurement selection. Open the fixture case to see measured sample counts, medians, and exploratory p95s. Open **Overview → Latency trends** for recent comparable points grouped by fixture, baseline and candidate environment.
4. Enable **Gate on comparable read-only fixture latency** in the project only when comparable measured captures are available. The setting is pinned at submission. The scheduler then adds measurement automatically.

One functional request supplies the schema and value comparison for each fixture. For GET, HEAD and OPTIONS, measurement adds one warm-up and ten measured tasks. The control plane waits for earlier phases of the same fixture before leasing its next sample. Only usable comparable HTTP observations with a 2xx or 3xx status count. A complete measured set with a successful warm-up is required for comparison. The median averages the two center values. p95 is nearest rank and exploratory at ten samples. Both versions must match the reported testbed conditions. A warning requires strictly more than 30% **and** strictly more than 50 ms. A pinned latency gate promotes the warning to breaking and makes a mandatory read-only case inconclusive when it lacks usable comparable measurements. A functional ERROR or an established FAIL retains the existing verdict precedence. Latency never repeats mutation requests.

## Configure an advisory diagnosis provider

Open **Settings → Advisory diagnosis provider** for the selected project. Enter a provider label, model, HTTPS Chat Completions base URL and your API key. Any provider that implements the OpenAI-compatible Chat Completions request and structured JSON response format can be used. The base URL must be allowlisted by the backend. Add its hostname to `INVARIANT_LLM_ALLOWED_HOSTS` and restart the backend before saving it. For example, a Groq-compatible base URL is `https://api.groq.com/openai/v1`.

The server encrypts the project key with AES-GCM before storing it in PostgreSQL. Create a 32-byte Base64 master key once and keep it outside Git. Reuse the same value on every backend restart, or saved credentials cannot be decrypted:

```bash
mkdir -p -m 700 "$HOME/.config/invariant"
chmod 700 "$HOME/.config/invariant"
if [ ! -e "$HOME/.config/invariant/llm-encryption-key" ]; then
  openssl rand -base64 32 > "$HOME/.config/invariant/llm-encryption-key"
  chmod 600 "$HOME/.config/invariant/llm-encryption-key"
else
  echo 'Keeping the existing encryption key.'
fi
```

Do not regenerate this key while encrypted credentials remain in the database. In Bash, load it before starting the backend:

```bash
export INVARIANT_LLM_ENCRYPTION_KEY="$(< "$HOME/.config/invariant/llm-encryption-key")"
java -jar backend/target/invariant-backend-0.1.0-SNAPSHOT.jar --spring.profiles.active=local-workspace
unset INVARIANT_LLM_ENCRYPTION_KEY
```

Fish users can load the same key using:

```fish
set -lx INVARIANT_LLM_ENCRYPTION_KEY (string trim < "$HOME/.config/invariant/llm-encryption-key")
java -jar backend/target/invariant-backend-0.1.0-SNAPSHOT.jar --spring.profiles.active=local-workspace
set -e INVARIANT_LLM_ENCRYPTION_KEY
```

The backend reads project settings and decrypts the key only when it runs a diagnosis. It never returns the key from the settings API. Keep provider keys out of the repo, frontend source, fixture headers, CI runner scripts and reports. In production, use a managed secret store and HTTPS. A provider endpoint must be HTTPS, must not include user information/query/fragment, and its hostname must exactly match an entry in `INVARIANT_LLM_ALLOWED_HOSTS`. Add an adapter to `DiagnosisProvider` for providers that do not implement the compatible API shape.

The project also needs **Allow advisory diagnosis using sanitized evidence** enabled. Provider failure leaves the deterministic verdict unchanged. Clear the project opt-in to stop future analysis calls.

Use a terminal already configured with the local workspace and database variables. For an authorized deployment, store the encryption key in the protected service environment and restart the service. [OpenAI-compatible Chat Completions format](https://platform.openai.com/docs/api-reference/chat)

The browser can request diagnosis for a failed case in a settled replay. A member or CI with `runs:submit` can upload a diagnostic event to `POST /api/v1/projects/{projectId}/run-evidence` before replay. Give it a unique idempotency key and send JSON such as the following. Replace the fixture UUID and commit with your actual values.

```json
{
  "fixtureId": "9ec47ef3-05f7-49a6-a610-e4a769423a87",
  "commitSha": "4b6b6b48f4c79c906378f22d6eeaf57f00c2cfab4",
  "source": "DIFF",
  "excerpt": "REQUIRED_PROPERTY_REMOVED_FROM_RESPONSE"
}
```

Link the returned ID in `evidenceRefs` on replay submission. The caller, project, commit and fixture must match. The evidence must be less than 24 hours old at attachment. The `excerpt` field accepts fixed diagnostic event codes that callers derive from local logs or diffs. [Event vocabulary](../backend/src/main/java/com/invariant/execution/DiagnosticEvidence.java)

Diagnosis sends at most 12 redacted signals with identifiers, rule IDs or event codes. It omits response bodies, headers, raw logs, URLs and field values. The provider has no tools and must return one known cause category, a confidence band and one to four existing same-case identifiers, or abstain. Each diagnosis gets one provider attempt, capped at 10 seconds and 768 completion tokens. A spent lease becomes an error and a manual retry creates a new request. The browser opens each verified link from the case. Upload and run-evidence expiry make cited content unavailable even if the diagnosis is retained. A failed provider call never changes a stored verdict. Clear the project opt-in to stop future analysis calls.

## Reproduce the evaluation

Run from the repository root against a **disposable database**. Build the project first. For the direct tests start a local backend with dispatch off. Export the URL and the same workspace key as the backend. The stub checks the HTTP exchange and citation handling without contacting Groq. Set `INVARIANT_DIAGNOSIS_TEST_PORT=18060` in the backend environment for stub-only runs. Its loopback client uses a synthetic credential.

```bash
export INVARIANT_BACKEND_URL=http://127.0.0.1:8080
python3 scripts/evaluate-p1.py quality
python3 scripts/evaluate-p1.py latency --stub-port 18060
python3 scripts/evaluate-p1.py diagnosis --stub-port 18060
```

For a live evaluation, start the backend with its stable `INVARIANT_LLM_ENCRYPTION_KEY`, unset the test-port override, and set the provider name, allowlisted endpoint, model and local key-file path. The runner saves that project-specific configuration through the same write-only API used by the Settings screen, then submits 20 labeled synthetic failures and two evidence-free cases. The key file is read into process memory and never printed or included in the result file.

```bash
export INVARIANT_EVAL_PROVIDER_NAME=Groq
export INVARIANT_EVAL_PROVIDER_ENDPOINT=https://api.groq.com/openai/v1
export INVARIANT_EVAL_MODEL=openai/gpt-oss-20b
export INVARIANT_EVAL_API_KEY_FILE="$HOME/.config/invariant/groq-key"
python3 scripts/evaluate-p1.py diagnosis
```

Use the provider URL and key file for your own provider. Record model, prompt version, token use, latency, provider errors, unsupported classifications and abstentions before assessing the release threshold. The stub results verify wiring and cannot establish model quality.

Run the packaged-agent benchmark with the [HTTPS workflow setup](../README.md#run-kafka-backed-execution-over-https), Redis and a disposable database. In the backend terminal, point `INVARIANT_DB_NAME` at a scratch database created in the Compose PostgreSQL service before starting the backend. In the benchmark terminal, use the same database name and container, and pass the development trust store to the Java agents so they trust the HTTPS backend:

```bash
docker exec invariant-postgres-1 psql -X -v ON_ERROR_STOP=1 -U invariant -d invariant \
  -c 'CREATE DATABASE invariant_benchmark'
# Set INVARIANT_DB_NAME=invariant_benchmark before starting the backend.
export INVARIANT_BENCH_DB_CONTAINER="$(docker compose ps -q postgres)"
export INVARIANT_DB_NAME=invariant_benchmark
export JAVA_TOOL_OPTIONS="-Djavax.net.ssl.trustStore=$tls_dir/trust.p12 -Djavax.net.ssl.trustStorePassword=local-test-ssl"
python3 scripts/benchmark-replay.py > /tmp/invariant-benchmark.jsonl
```

The benchmark creates its own fixtures, checks a matched 100 ms mock target, and records warm-up and three measured repetitions at 100 and 500 cases and each concurrency of 1, 5 and 10. It reports queue delay separately from the lease span minus measured target HTTP time. This overhead includes local TLS and worker preparation.

## Demo order

1. Run the clean hosted workflow to show the pinned baseline and redacted JSON/JUnit reports. Run the breaking scenario and open the exact `/active` pointer. Restore the clean seed and rerun to PASS. [Hosted workflow and evidence](part-5-deployment-guide.md#staging-verification-record)
2. On the local P1 build, run `python3 scripts/evaluate-p1.py latency --stub-port 18060` to demonstrate the real-agent controlled delay, advisory PASS, explicit gate FAIL, and missing-evidence INCONCLUSIVE. In the browser open the measured case and verified trend point. The harness also verifies a broken candidate, opens a cited evidence record and simulates provider failure.
3. To demo live diagnosis, repeat the missing-field replay using an uploaded synthetic evidence code, then request diagnosis from the case. Present the provider's hypothesis along with the cited evidence and deterministic diff. Keep an approved snapshot frozen throughout.
