package com.invariant.execution;

import static com.invariant.execution.ExecutionStore.*;

import java.security.MessageDigest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Set;
import java.util.UUID;

import com.invariant.api.ApiError;
import com.invariant.api.ApiInput;
import com.invariant.comparison.ComparisonPolicy;
import com.invariant.comparison.DeterministicComparator;
import com.invariant.comparison.Finding;
import com.invariant.comparison.Observation;
import com.invariant.comparison.ResponseSchema;
import com.invariant.project.ProjectService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

@Service
class ExecutionService {
    private static final Set<String> ERRORS = Set.of("TARGET_TIMEOUT", "TARGET_UNREACHABLE", "LOCAL_MAPPING_MISSING",
            "SECRET_REFERENCE_MISSING", "TARGET_POLICY_DENIED", "MUTATION_ISOLATION_MISSING", "PINNED_FORMAT_UNSUPPORTED",
            "REDACTION_FAILED", "RESULT_VALIDATION_FAILED", "TRANSIENT_EXECUTOR_FAILURE", "EXECUTOR_FAILURE");
    private static final String TASK = """
            SELECT t.id,t.run_case_id,t.sample_index,t.sample_phase,t.is_mutation,t.state,t.attempt_count,t.lease_version,t.lease_owner_id,t.lease_expires_at,
                   t.fixture_revision_id,c.test_case_id,f.revision_no,f.created_at AS fixture_created,f.name,
                   f.method,f.path,f.query_pairs,f.headers,f.request_body,f.comparison_policy,f.explicit_schema,
                   f.comparison_policy_revision_id,f.fixture_format_version,f.is_mandatory
            FROM invariant.execution_tasks t JOIN invariant.run_cases c
              ON (c.project_id,c.id)=(t.project_id,t.run_case_id)
            JOIN invariant.test_case_revisions f ON (f.project_id,f.id)=(t.project_id,t.fixture_revision_id)
            WHERE t.project_id=:project AND t.run_id=:run
            """;
    private static final String SAMPLE_ORDER = """
            AND NOT EXISTS (
                SELECT 1 FROM invariant.execution_tasks prior
                WHERE (prior.project_id,prior.run_case_id)=(t.project_id,t.run_case_id)
                  AND prior.sample_index<t.sample_index AND prior.state NOT IN ('SUCCEEDED','TERMINAL_ERROR')
            )
            """;
    private final ExecutionStore store;
    private final LatencyRollups latency;
    private final ProjectService projects;

    ExecutionService(ExecutionStore store, ProjectService projects, LatencyRollups latency) {
        this.store = store;
        this.projects = projects;
        this.latency = latency;
    }

    record Run(UUID project, UUID id, UUID baseline, String mode, String status, UUID environment, int envVersion,
               UUID policy, int policyVersion, JsonNode rules, String engine, JsonNode testbed, int timeout, int cap,
               int concurrency, boolean mutations, boolean latencyGate, OffsetDateTime deadline) {
        boolean replay() { return mode.equals("REPLAY"); }
        boolean terminal() { return status.equals("COMPLETED") || status.equals("ERROR"); }
    }

    record Task(UUID id, UUID caseId, ObjectNode revision, int format, boolean mutation,
                String state, int attempt, long version, UUID owner, OffsetDateTime expires, int sample, String phase) {
        boolean functional() { return phase.equals("FUNCTIONAL"); }
    }

    @Transactional
    public JsonNode claim(UUID id, UUID correlation) {
        UUID project = store.projectOf("run", id);
        projects.lock(project);
        Run run = run(project, id);
        if (run.terminal()) {
            return null;
        }
        reconcile(run, false);
        if (finish(run)) {
            return null;
        }
        // The one-shot runner uses one slot per run and performs target I/O outside the database transaction.
        Task task = store.jdbc.sql(TASK + """
                  AND t.state='PENDING' AND NOT EXISTS (SELECT 1 FROM invariant.execution_tasks active
                     WHERE active.project_id=:project AND active.run_id=:run AND active.state='RUNNING')
                """ + SAMPLE_ORDER + " ORDER BY t.sample_index,t.id LIMIT 1").param("project", project).param("run", id).query(ExecutionService::task)
                .optional().orElse(null);
        if (task == null) {
            return null;
        }
        UUID agent = localAgent(run);
        store.jdbc.sql("""
                UPDATE invariant.execution_tasks SET dispatch_ready_at=COALESCE(dispatch_ready_at,clock_timestamp())
                WHERE project_id=:project AND id=:task
                """).param("project",project).param("task",task.id()).update();
        store.jdbc.sql("""
                UPDATE invariant.outbox_events SET published_at=clock_timestamp()
                WHERE project_id=:project AND task_id=:task AND kind='TASK_DISPATCH'
                """).param("project", project).param("task", task.id()).update();
        return lease(run, task, agent, correlation, 60);
    }

    JsonNode lease(Run run, Task task, UUID agent, UUID correlation, int seconds) {
        UUID project = run.project();
        UUID id = run.id();
        int attempt = task.attempt() + 1;
        long fence = task.version() + 1;
        OffsetDateTime expires = store.jdbc.sql("""
                UPDATE invariant.execution_tasks SET state='RUNNING', attempt_count=:attempt, lease_version=:fence, lease_owner_id=:agent,
                    lease_expires_at=LEAST(:deadline,clock_timestamp()+make_interval(secs=>:seconds))
                WHERE project_id=:project AND id=:task RETURNING lease_expires_at
                """).param("agent", agent).param("project", project).param("task", task.id())
                .param("attempt",attempt).param("fence",fence).param("seconds",seconds)
                .param("deadline", run.deadline()).query(OffsetDateTime.class).single();
        store.jdbc.sql("""
                INSERT INTO invariant.execution_attempts
                  (project_id,task_id,attempt_number,lease_version,agent_id,correlation_id,started_at)
                VALUES (:project,:task,:attempt,:fence,:agent,:correlation,clock_timestamp())
                """).param("project", project).param("task",task.id()).param("agent", agent)
                .param("attempt",attempt).param("fence",fence).param("correlation", correlation).update();
        if (run.status().equals("QUEUED")) {
            store.jdbc.sql("UPDATE invariant.runs SET status='RUNNING' WHERE project_id=:project AND id=:run")
                    .param("project", project).param("run", id).update();
        }
        ObjectNode result = JSON.createObjectNode().put("taskId", task.id().toString()).put("runId", id.toString())
                .put("mode", run.mode()).put("attemptNumber", attempt).put("leaseVersion", fence)
                .put("leaseExpiresAt", expires.toInstant().toString()).put("deadlineAt", run.deadline().toInstant().toString())
                .put("sampleIndex", task.sample()).put("samplePhase", task.phase()).put("fixtureFormatVersion", task.format())
                .put("comparisonEngineVersion", run.engine()).put("redactionPolicyRevisionId", run.policy().toString())
                .put("redactionPolicyFormatVersion", run.policyVersion()).put("timeoutMs", run.timeout())
                .put("responseCapBytes", run.cap()).put("concurrency", run.concurrency()).put("mutationAllowed", run.mutations());
        result.set("fixtureRevision", task.revision());
        result.set("environment", environment(run));
        result.set("testbed", run.testbed());
        result.set("redactionPolicy", run.rules());
        if (run.replay()) {
            result.set("approvedReference", reference(run, task));
        }
        return result;
    }

    @Transactional
    public JsonNode result(UUID id, UUID taskId, String key, JsonNode input) {
        UUID project = store.projectOf("run", id);
        projects.lock(project);
        Run run = run(project, id);
        return commit(run, task(run, taskId), null, false, false, key, input);
    }

    JsonNode commit(Run run, Task task, UUID agent, boolean receiptOnly, boolean retries, String key, JsonNode input) {
        checkKey(key);
        UUID project = run.project();
        UUID taskId = task.id();
        int attempt = ApiInput.number(input.path("attemptNumber"), "/attemptNumber", 3);
        long lease = fence(input);
        byte[] hash = digest(JSON.writeValueAsString(canonical(input)));
        var prior = store.jdbc.sql("""
                SELECT * FROM invariant.attempt_receipts WHERE project_id=:project AND task_id=:task AND attempt_number=:attempt
                """).param("project", project).param("task", taskId).param("attempt",attempt).query((rs, n) -> {
            if (rs.getLong("lease_version") != lease || agent != null && !agent.equals(uuid(rs,"agent_id"))) {
                throw staleLease();
            }
            if (!rs.getString("idempotency_key").equals(key) || !MessageDigest.isEqual(rs.getBytes("payload_digest"), hash)) {
                throw conflict("RESULT_CONFLICT", "An attempt can commit only one result.");
            }
            return receipt(taskId, attempt, uuid(rs,"id"), time(rs,"committed_at"), rs.getString("task_state_at_commit"),
                    uuid(rs, "task_result_id"));
        }).optional();
        if (prior.isPresent()) {
            return prior.get();
        }
        OffsetDateTime now = store.jdbc.sql("SELECT clock_timestamp()").query(OffsetDateTime.class).single();
        if (receiptOnly || run.terminal() || !task.state().equals("RUNNING") || !now.isBefore(task.expires())
                || lease != task.version() || attempt != task.attempt() || agent != null && !agent.equals(task.owner())) {
            throw staleLease();
        }

        String outcome = ApiInput.text(input.path("outcome"), "/outcome", true);
        String reason = null;
        String requestState = null;
        UUID taskResult = null;
        if (outcome.equals("OBSERVED")) {
            ApiInput.object(input, "", "attemptNumber", "leaseVersion", "outcome", "observation", "testbed",
                    "findings", "evidenceComplete", "evidenceIssues");
            if (!input.path("findings").isArray()
                    || (input.has("evidenceIssues") && !input.path("evidenceIssues").isArray())) {
                throw ApiError.invalid("/findings", "ARRAY_REQUIRED");
            }
            taskResult = UUID.randomUUID();
            saveObservation(run, task, taskResult, input);
        } else if (outcome.equals("EXECUTION_ERROR")) {
            ApiInput.object(input, "", "attemptNumber", "leaseVersion", "outcome", "reasonCode", "requestState");
            reason = ApiInput.text(input.path("reasonCode"), "/reasonCode", true);
            requestState = ApiInput.text(input.path("requestState"), "/requestState", true);
            if (!ERRORS.contains(reason) || !Set.of("NOT_SENT", "MAY_HAVE_REACHED_TARGET").contains(requestState)) {
                throw ApiError.invalid("", "INVALID_EXECUTION_ERROR");
            }
        } else {
            throw ApiError.invalid("/outcome", "INVALID_EXECUTION_OUTCOME");
        }
        boolean retry = retries && "TRANSIENT_EXECUTOR_FAILURE".equals(reason) && !task.mutation()
                && attempt < 3 && now.plusSeconds(attempt).isBefore(run.deadline());
        String taskState = taskResult != null ? "SUCCEEDED" : retry ? "RETRY_WAIT" : "TERMINAL_ERROR";
        store.jdbc.sql("""
                UPDATE invariant.execution_attempts SET state=CAST(:outcome AS invariant.attempt_state),
                    completed_at=:completed, duration_ms=GREATEST(0,
                        (EXTRACT(EPOCH FROM (CAST(:completed AS timestamptz)-started_at))*1000)::int),
                    reason_code=:reason,request_state=CAST(:certainty AS invariant.request_state)
                WHERE project_id=:project AND task_id=:task AND attempt_number=:attempt
                """).param("attempt",attempt).param("outcome",outcome).param("reason",reason).param("certainty",requestState)
                .param("completed",store.jdbc.sql("SELECT clock_timestamp()").query(OffsetDateTime.class).single())
                .param("project",project).param("task",taskId).update();
        store.jdbc.sql("""
                UPDATE invariant.execution_tasks SET state=CAST(:state AS invariant.task_state),
                    terminal_reason_code=:terminal, next_attempt_at=CAST(:retryAt AS timestamptz),
                    lease_owner_id=NULL,lease_expires_at=NULL
                WHERE project_id=:project AND id=:task
                """).param("state",taskState).param("terminal",retry ? null : reason)
                .param("retryAt",retry ? now.plusSeconds(attempt) : null).param("project",project).param("task",taskId).update();
        UUID receiptId = UUID.randomUUID();
        String committed = store.jdbc.sql("""
                INSERT INTO invariant.attempt_receipts
                  (project_id,task_id,attempt_number,lease_version,agent_id,id,idempotency_key,payload_digest,
                   committed_at,task_state_at_commit,task_result_id)
                VALUES (:project,:task,:attempt,:fence,:agent,:id,:key,:hash,clock_timestamp(),CAST(:state AS invariant.task_state),:result)
                RETURNING committed_at
                """).param("project",project).param("task",taskId).param("agent",task.owner()).param("id",receiptId)
                .param("attempt",attempt).param("fence",lease).param("key",key).param("hash",hash).param("state",taskState).param("result",taskResult)
                .query(OffsetDateTime.class).single().toInstant().toString();
        if (!run.replay()) {
            bumpBaseline(run);
        }
        finish(run,task.caseId());
        return receipt(taskId, attempt, receiptId, committed, taskState, taskResult);
    }

    Task task(Run run, UUID id) {
        return store.jdbc.sql(TASK + " AND t.id=:task").param("project",run.project()).param("run",run.id())
                .param("task",id).query(ExecutionService::task).optional().orElseThrow(ApiError::notFound);
    }

    java.util.List<Task> ready(Run run, int capacity) {
        return store.jdbc.sql(TASK + """
                AND t.state='PENDING' AND t.dispatch_ready_at IS NOT NULL
                """ + SAMPLE_ORDER + " ORDER BY t.sample_index,t.created_at,t.id LIMIT :capacity").param("project",run.project()).param("run",run.id()).param("capacity",capacity)
                .query(ExecutionService::task).list();
    }

    static long fence(JsonNode input) {
        JsonNode value = input.path("leaseVersion");
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.asLong() <= 0) {
            throw ApiError.invalid("/leaseVersion","LEASE_VERSION_REQUIRED");
        }
        return value.asLong();
    }

    private void saveObservation(Run run, Task task, UUID result, JsonNode input) {
        JsonNode revision = task.revision();
        var policy = JSON.treeToValue(revision.path("policy"), ComparisonPolicy.class);
        JsonNode requestHeaders = revision.path("request").path("headers");
        Observation observation = RunEvidence.read(input.path("observation"), policy, run.rules(), requestHeaders);
        ObjectNode actual = testbed(input.path("testbed"));
        boolean equivalent = comparable(run.testbed(), actual, task.mutation());
        Observation baseline = null;
        boolean inferred = false;
        JsonNode schema = revision.get("schema");
        if (run.replay()) {
            JsonNode reference = reference(run, task);
            baseline = RunEvidence.read(reference.path("observations").path(0), policy, run.rules(), requestHeaders);
            inferred = reference.path("schemaSource").asString().equals("INFERRED");
            equivalent &= comparable(reference.path("testbed"), actual, task.mutation());
        }
        // Canonical comparison is derived again from the frozen policy and safe evidence.
        var evaluation = DeterministicComparator.evaluate(baseline, observation, policy,
                schema == null ? null : ResponseSchema.compile(schema), inferred, equivalent);
        boolean complete = ApiInput.flag(input.path("evidenceComplete"), "/evidenceComplete") && evaluation.evidenceComplete();
        store.jdbc.sql("""
                INSERT INTO invariant.task_results
                  (project_id,id,run_id,run_case_id,task_id,attempt_number,http_status,body_state,elapsed_ms,evidence_complete)
                VALUES (:project,:id,:run,:case,:task,:attempt,:status,CAST(:bodyState AS invariant.body_state),:elapsed,:complete)
                """).param("project",run.project()).param("id",result).param("run",run.id()).param("case",task.caseId())
                .param("task",task.id()).param("attempt",task.attempt()).param("status",observation.status()).param("bodyState",observation.bodyState().name())
                .param("elapsed",observation.elapsedMs()).param("complete",complete).update();
        var issues = JSON.createArrayNode();
        observation.redactedPaths().forEach(path -> issues.addObject().put("code","REMOVED_BODY_PATH").put("path",path));
        observation.redactedHeaders().forEach(name -> issues.addObject().put("code","REMOVED_HEADER").put("path",name));
        for (Finding finding : task.functional() ? evaluation.findings() : java.util.List.<Finding>of()) {
            saveFinding(run, task, result, finding);
            if (finding.severity() == Finding.Severity.INCONCLUSIVE) {
                issues.addObject().put("code",finding.ruleId()).put("path",finding.pointer());
            }
        }
        store.jdbc.sql("""
                INSERT INTO invariant.task_observations
                  (project_id,task_result_id,selected_headers,normalized_body,effective_schema,observed_testbed,evidence_issues)
                VALUES (:project,:result,CAST(:headers AS jsonb),CAST(:body AS jsonb),CAST(:schema AS jsonb),
                    CAST(:testbed AS jsonb),CAST(:issues AS jsonb))
                """).param("project",run.project()).param("result",result)
                .param("headers",JSON.writeValueAsString(observation.headers())).param("body",string(observation.body()))
                .param("schema",string(schema)).param("testbed",JSON.writeValueAsString(actual))
                .param("issues",JSON.writeValueAsString(issues)).update();
    }

    private void saveFinding(Run run, Task task, UUID result, Finding finding) {
        UUID id = UUID.randomUUID();
        store.jdbc.sql("""
                INSERT INTO invariant.findings
                    (project_id,id,run_id,run_case_id,task_result_id,rule_id,severity,pointer,reason_code)
                VALUES (:project,:id,:run,:case,:result,:rule,CAST(:severity AS invariant.finding_severity),:pointer,:reason)
                """).param("project",run.project()).param("id",id).param("run",run.id()).param("case",task.caseId())
                .param("result",result).param("rule",finding.ruleId()).param("severity",finding.severity().name())
                .param("pointer",finding.pointer()).param("reason",finding.reason()).update();
        if (finding.expected() != null || finding.actual() != null) {
            store.jdbc.sql("""
                    INSERT INTO invariant.finding_payloads (project_id,finding_id,expected,actual)
                    VALUES (:project,:id,CAST(:expected AS jsonb),CAST(:actual AS jsonb))
                    """).param("project",run.project()).param("id",id).param("expected",string(finding.expected()))
                    .param("actual",string(finding.actual())).update();
        }
    }

    void reconcile(Run run, boolean allowRetries) {
        OffsetDateTime cutoff = store.jdbc.sql("SELECT clock_timestamp()").query(OffsetDateTime.class).single();
        boolean deadline = !cutoff.isBefore(run.deadline());
        // One cutoff and the shared project lock keep the task and attempt transitions atomic.
        store.jdbc.sql("""
                WITH lost AS (
                    SELECT t.id,t.attempt_count,
                        CASE WHEN :deadline THEN 'DEADLINE_EXCEEDED'
                             WHEN a.revoked_at IS NOT NULL THEN 'AGENT_REVOKED'
                             WHEN a.scoped_run_id IS NULL AND b.agent_id IS NULL THEN 'AGENT_BINDING_REMOVED'
                             WHEN t.lease_expires_at <= :cutoff THEN 'LEASE_LOST' END AS reason
                    FROM invariant.execution_tasks t JOIN invariant.execution_agents a
                      ON (a.project_id,a.id)=(t.project_id,t.lease_owner_id)
                    LEFT JOIN invariant.agent_environment_bindings b
                      ON (b.project_id,b.agent_id,b.environment_id)=(a.project_id,a.id,:environment)
                    WHERE t.project_id=:project AND t.run_id=:run AND t.state='RUNNING'
                )
                UPDATE invariant.execution_attempts a SET state='LEASE_LOST',completed_at=:cutoff,
                    duration_ms=GREATEST(0,(EXTRACT(EPOCH FROM (CAST(:cutoff AS timestamptz)-a.started_at))*1000)::int),
                    reason_code=lost.reason,request_state='MAY_HAVE_REACHED_TARGET'
                FROM lost WHERE a.project_id=:project AND a.task_id=lost.id AND a.attempt_number=lost.attempt_count
                    AND a.state='RUNNING' AND lost.reason IS NOT NULL
                """).param("project",run.project()).param("run",run.id()).param("cutoff",cutoff)
                .param("environment",run.environment()).param("deadline",deadline).update();
        int changed = store.jdbc.sql("""
                WITH lost AS (
                    SELECT t.id,a.reason_code,
                        (:retries AND NOT t.is_mutation AND t.attempt_count < 3 AND NOT :deadline
                          AND CAST(:cutoff AS timestamptz)+make_interval(secs=>t.attempt_count) < :runDeadline) AS retry
                    FROM invariant.execution_tasks t JOIN invariant.execution_attempts a
                      ON (a.project_id,a.task_id,a.attempt_number)=(t.project_id,t.id,t.attempt_count)
                    WHERE t.project_id=:project AND t.run_id=:run AND t.state='RUNNING' AND a.state='LEASE_LOST'
                )
                UPDATE invariant.execution_tasks t SET
                    state=(CASE WHEN lost.retry THEN 'RETRY_WAIT' ELSE 'TERMINAL_ERROR' END)::invariant.task_state,
                    terminal_reason_code=CASE WHEN NOT lost.retry THEN lost.reason_code END,
                    next_attempt_at=CASE WHEN lost.retry THEN CAST(:cutoff AS timestamptz)
                        +make_interval(secs=>t.attempt_count) END,
                    lease_owner_id=NULL,lease_expires_at=NULL
                FROM lost WHERE t.project_id=:project AND t.id=lost.id
                """).param("project",run.project()).param("run",run.id()).param("cutoff",cutoff)
                .param("deadline",deadline).param("retries",allowRetries).param("runDeadline",run.deadline()).update();
        if (deadline) {
            changed += store.jdbc.sql("""
                    UPDATE invariant.execution_tasks SET state='TERMINAL_ERROR',next_attempt_at=NULL,
                        terminal_reason_code='DEADLINE_EXCEEDED'
                    WHERE project_id=:project AND run_id=:run AND state IN ('PENDING','RETRY_WAIT')
                    """).param("project",run.project()).param("run",run.id()).update();
        } else if (allowRetries) {
            store.jdbc.sql("""
                    UPDATE invariant.execution_tasks SET state='PENDING',next_attempt_at=NULL
                    WHERE project_id=:project AND run_id=:run AND state='RETRY_WAIT' AND next_attempt_at <= :cutoff
                    """).param("project",run.project()).param("run",run.id()).param("cutoff",cutoff).update();
        }
        if (changed > 0 && !run.replay()) {
            bumpBaseline(run);
        }
    }

    private void settleCases(Run run, UUID caseId) {
        // Derive a case verdict only after every logical task in that case has settled.
        store.jdbc.sql("""
                WITH settled AS (
                    SELECT c.id, bool_or(t.state='TERMINAL_ERROR') FILTER (WHERE t.sample_phase='FUNCTIONAL') AS errored,
                        bool_and(tr.evidence_complete IS TRUE) FILTER (WHERE t.sample_phase='FUNCTIONAL') AS complete
                    FROM invariant.run_cases c JOIN invariant.execution_tasks t
                      ON (t.project_id,t.run_id,t.run_case_id)=(c.project_id,c.run_id,c.id)
                    LEFT JOIN invariant.task_results tr ON (tr.project_id,tr.task_id)=(t.project_id,t.id)
                    WHERE c.project_id=:project AND c.run_id=:run AND c.case_verdict IS NULL
                        AND (CAST(:caseId AS uuid) IS NULL OR c.id=:caseId)
                    GROUP BY c.id HAVING bool_and(t.state IN ('SUCCEEDED','TERMINAL_ERROR'))
                )
                UPDATE invariant.run_cases c SET case_verdict=(CASE
                    WHEN EXISTS (SELECT 1 FROM invariant.findings f
                        WHERE (f.project_id,f.run_case_id)=(c.project_id,c.id) AND f.severity='BREAKING') THEN 'FAIL'
                    WHEN settled.errored THEN 'ERROR'
                    WHEN NOT settled.complete OR (:gate AND c.latency_summary IS NOT NULL
                        AND c.latency_summary->>'status'<>'COMPARABLE') THEN 'INCONCLUSIVE'
                    ELSE 'PASS' END)::invariant.verdict
                FROM settled WHERE c.project_id=:project AND c.run_id=:run AND c.id=settled.id
                """).param("project",run.project()).param("run",run.id()).param("gate",run.latencyGate())
                .param("caseId",caseId).update();
    }

    boolean finish(Run run) {
        return finish(run,null);
    }

    private boolean finish(Run run, UUID caseId) {
        // A receipt settles at most its own case. Reconciliation can settle several cases.
        latency.settle(run,caseId);
        if (run.replay()) {
            settleCases(run,caseId);
        }
        boolean open = store.jdbc.sql("""
                SELECT EXISTS(SELECT 1 FROM invariant.execution_tasks
                    WHERE project_id=:project AND run_id=:run AND state NOT IN ('SUCCEEDED','TERMINAL_ERROR'))
                """).param("project",run.project()).param("run",run.id()).query(Boolean.class).single();
        if (open) {
            return false;
        }
        var counts = store.jdbc.sql("""
                SELECT count(*) FILTER (WHERE f.is_mandatory AND t.state='TERMINAL_ERROR' AND t.sample_phase='FUNCTIONAL'),
                       count(*) FILTER (WHERE f.is_mandatory AND c.case_verdict IS DISTINCT FROM 'PASS'),
                       count(*) FILTER (WHERE c.case_verdict='FAIL')
                FROM invariant.execution_tasks t JOIN invariant.run_cases c
                   ON (c.project_id,c.id)=(t.project_id,t.run_case_id)
                JOIN invariant.test_case_revisions f ON (f.project_id,f.id)=(c.project_id,c.fixture_revision_id)
                WHERE t.project_id=:project AND t.run_id=:run
                """).param("project",run.project()).param("run",run.id())
                .query((rs,n) -> new long[]{rs.getLong(1),rs.getLong(2),rs.getLong(3)}).single();
        String status = counts[0] > 0 ? "ERROR" : "COMPLETED";
        String verdict = !run.replay() ? null : counts[2] > 0 ? "FAIL" : counts[0] > 0 ? "ERROR"
                : counts[1] > 0 ? "INCONCLUSIVE" : "PASS";
        store.jdbc.sql("""
                UPDATE invariant.runs SET status=CAST(:status AS invariant.run_state),
                    verdict=CAST(:verdict AS invariant.verdict),completed_at=clock_timestamp(),
                    reason_code=CASE WHEN :status='ERROR' THEN 'MANDATORY_EXECUTION_ERROR' END
                WHERE project_id=:project AND id=:run
                """).param("status",status).param("verdict",verdict).param("project",run.project()).param("run",run.id()).update();
        store.jdbc.sql("""
                INSERT INTO invariant.run_evidence_retention (project_id,run_id,purge_after)
                SELECT project_id,id,completed_at+make_interval(days=>retention_days)
                FROM invariant.runs WHERE project_id=:project AND id=:run
                """).param("project",run.project()).param("run",run.id()).update();
        return true;
    }

    private UUID localAgent(Run run) {
        UUID id = UUID.randomUUID();
        return store.jdbc.sql("""
                INSERT INTO invariant.execution_agents
                    (project_id,id,name,credential_digest,scoped_run_id,scoped_environment_id,protocol_version,
                     agent_version,expires_at,receipt_expires_at,last_seen_at)
                VALUES (:project,:id,'Local runner',:digest,:run,:environment,1,'local',
                        :expires,CAST(:expires AS timestamptz)+interval '10 minutes',clock_timestamp())
                ON CONFLICT (project_id,scoped_run_id) WHERE scoped_run_id IS NOT NULL AND revoked_at IS NULL
                DO UPDATE SET last_seen_at=clock_timestamp() RETURNING id
                """).param("project",run.project()).param("id",id).param("digest",digest(UUID.randomUUID().toString()))
                .param("run",run.id()).param("environment",run.environment()).param("expires",run.deadline())
                .query(UUID.class).single();
    }

    private void bumpBaseline(Run run) {
        store.jdbc.sql("""
                UPDATE invariant.baseline_revisions SET row_version=row_version+1
                WHERE project_id=:project AND id=:id AND state='DRAFT'
                """).param("project",run.project()).param("id",run.baseline()).update();
    }

    Run run(UUID project, UUID id) {
        return store.jdbc.sql("""
                SELECT r.*,p.format_version,p.rules FROM invariant.runs r JOIN invariant.redaction_policy_revisions p
                   ON (p.project_id,p.id)=(r.project_id,r.redaction_revision_id)
                WHERE r.project_id=:project AND r.id=:run
                """).param("project",project).param("run",id).query((rs,n) -> new Run(project,id,uuid(rs,"baseline_id"),
                rs.getString("mode"),rs.getString("status"),uuid(rs,"environment_id"),rs.getInt("environment_revision_no"),
                uuid(rs,"redaction_revision_id"),rs.getInt("format_version"),json(rs,"rules"),
                rs.getString("comparison_engine_version"),json(rs,"declared_testbed"),rs.getInt("timeout_ms"),
                rs.getInt("response_cap_bytes"),rs.getInt("concurrency"),rs.getBoolean("mutations_enabled"),rs.getBoolean("latency_gate_enabled"),
                rs.getObject("deadline_at", OffsetDateTime.class))).single();
    }

    private JsonNode environment(Run run) {
        return store.jdbc.sql("""
                SELECT * FROM invariant.environment_revisions
                WHERE project_id=:project AND environment_id=:id AND revision_no=:version
                """).param("project",run.project()).param("id",run.environment()).param("version",run.envVersion())
                .query((rs,n) -> {
                    var view = JSON.createObjectNode().put("id",run.environment().toString())
                            .put("projectId",run.project().toString()).put("version",run.envVersion())
                            .put("createdAt",time(rs,"created_at")).put("alias",rs.getString("alias_snapshot"))
                            .put("role",rs.getString("role")).put("baseUrl",rs.getString("base_url")).putNull("retiredAt")
                            .put("timeoutMs",rs.getObject("timeout_ms",Integer.class))
                            .put("concurrency",rs.getObject("concurrency",Integer.class));
                    view.set("allowedHosts",JSON.valueToTree(rs.getArray("allowed_hosts").getArray()));
                    view.set("secretRefs",JSON.valueToTree(rs.getArray("secret_refs").getArray()));
                    return view;
                }).single();
    }

    private JsonNode reference(Run run, Task task) {
        return store.jdbc.sql("""
                SELECT o.*,tr.http_status,tr.body_state,tr.elapsed_ms FROM invariant.baseline_observations o
                JOIN invariant.run_cases c ON (c.project_id,c.id)=(o.project_id,o.capture_case_id)
                JOIN invariant.task_results tr ON (tr.project_id,tr.id)=(o.project_id,o.task_result_id)
                WHERE o.project_id=:project AND o.baseline_id=:baseline AND c.fixture_revision_id=:revision
                """).param("project",run.project()).param("baseline",run.baseline())
                .param("revision",UUID.fromString(task.revision().path("id").asString())).query((rs,n) -> {
                    JsonNode schema = json(rs,"effective_schema");
                    var view = JSON.createObjectNode().put("baselineRevisionId",run.baseline().toString())
                            .put("schemaSource",schema != null ? "EXPLICIT" : rs.getString("body_state").equals("JSON")
                                    ? "INFERRED" : "NONE");
                    view.putArray("observations").add(RunEvidence.observation(rs));
                    view.set("testbed",json(rs,"observed_testbed"));
                    if (schema != null) {
                        view.set("schema",schema);
                    }
                    return view;
                }).optional().orElseThrow(() -> conflict("BASELINE_UNAVAILABLE","Approved evidence is unavailable."));
    }

    private static Task task(ResultSet rs, int n) throws SQLException {
        var revision = JSON.createObjectNode().put("id",rs.getString("fixture_revision_id"))
                .put("testCaseId",rs.getString("test_case_id")).put("version",rs.getInt("revision_no"))
                .put("createdAt",time(rs,"fixture_created")).put("name",rs.getString("name"))
                .put("comparisonPolicyRevisionId",rs.getString("comparison_policy_revision_id"))
                .put("mandatory",rs.getBoolean("is_mandatory"));
        var request = revision.putObject("request").put("method",rs.getString("method")).put("path",rs.getString("path"));
        request.set("query",json(rs,"query_pairs"));
        request.set("headers",json(rs,"headers"));
        set(request,"body",json(rs,"request_body"));
        set(revision,"schema",json(rs,"explicit_schema"));
        revision.set("policy",json(rs,"comparison_policy"));
        return new Task(uuid(rs,"id"),uuid(rs,"run_case_id"),revision,rs.getInt("fixture_format_version"),
                rs.getBoolean("is_mutation"),rs.getString("state"),rs.getInt("attempt_count"),
                rs.getLong("lease_version"),uuid(rs,"lease_owner_id"),rs.getObject("lease_expires_at",OffsetDateTime.class),
                rs.getInt("sample_index"),rs.getString("sample_phase"));
    }

    private static void set(ObjectNode node, String key, JsonNode value) {
        if (value != null) {
            node.set(key,value);
        }
    }

    private static ObjectNode receipt(UUID task, int attempt, UUID id, String time, String state, UUID result) {
        var response = JSON.createObjectNode().put("receiptId",id.toString()).put("taskId",task.toString())
                .put("attemptNumber",attempt).put("committedAt",time).put("taskState",state);
        if (result != null) {
            response.put("taskResultId",result.toString());
        }
        return response;
    }

    static ApiError staleLease() {
        return conflict("STALE_LEASE", "The task lease is no longer active.");
    }

    private static String string(JsonNode node) {
        return node == null ? null : JSON.writeValueAsString(node);
    }

    private static JsonNode canonical(JsonNode input) {
        if (input.isArray()) {
            var out = JSON.createArrayNode();
            input.forEach(value -> out.add(canonical(value)));
            return out;
        }
        if (input.isObject()) {
            var out = JSON.createObjectNode();
            input.propertyNames().stream().sorted().forEach(name -> out.set(name,canonical(input.path(name))));
            return out;
        }
        return input;
    }
}
