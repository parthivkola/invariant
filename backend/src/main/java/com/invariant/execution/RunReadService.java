package com.invariant.execution;

import static com.invariant.execution.ExecutionStore.*;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Locale;
import java.util.Set;
import com.invariant.api.ApiInput;
import java.util.UUID;

import com.invariant.api.ApiError;
import com.invariant.api.Pagination;
import com.invariant.comparison.ComparisonPolicy;
import com.invariant.comparison.DeterministicComparator;
import com.invariant.comparison.ResponseSchema;
import com.invariant.fixture.FixtureValidator;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

@Service
class RunReadService {
    private static final String CASE = """
            SELECT c.*, f.name, f.is_mandatory, f.explicit_schema, f.comparison_policy_revision_id, f.comparison_policy,
                   r.redaction_revision_id, r.baseline_id, r.mode, progress.state, tr.id AS task_result,
                   p.diagnosis_enabled, diagnostic.state AS diagnosis_state,
                   (e.purge_after <= clock_timestamp()) AS expired
            FROM invariant.run_cases c JOIN invariant.test_case_revisions f
                ON (f.project_id,f.id)=(c.project_id,c.fixture_revision_id)
            JOIN invariant.runs r ON (r.project_id,r.id)=(c.project_id,c.run_id)
            JOIN invariant.projects p ON p.id=c.project_id
            LEFT JOIN LATERAL (SELECT state FROM invariant.diagnoses d
                WHERE (d.project_id,d.run_case_id)=(c.project_id,c.id)
                ORDER BY request_number DESC LIMIT 1) diagnostic ON true
            JOIN LATERAL (SELECT CASE
                WHEN count(*)=0 OR bool_or(t.state NOT IN ('SUCCEEDED','TERMINAL_ERROR')) THEN 'PENDING'
                WHEN bool_or(t.state='TERMINAL_ERROR' AND t.sample_phase='FUNCTIONAL') THEN 'TERMINAL_ERROR' ELSE 'SUCCEEDED' END AS state
                FROM invariant.execution_tasks t WHERE (t.project_id,t.run_case_id)=(c.project_id,c.id)) progress ON true
            LEFT JOIN invariant.execution_tasks t ON (t.project_id,t.run_case_id)=(c.project_id,c.id) AND t.sample_index=0
            LEFT JOIN invariant.task_results tr ON (tr.project_id,tr.task_id)=(t.project_id,t.id)
            LEFT JOIN invariant.run_evidence_retention e ON (e.project_id,e.run_id)=(c.project_id,c.run_id)
            """;
    private final ExecutionStore store;
    private final Pagination pagination;
    private final ExecutionRedis redis;

    RunReadService(ExecutionStore store, Pagination pagination, ExecutionRedis redis) {
        this.store = store;
        this.pagination = pagination;
        this.redis = redis;
    }

    record Case(UUID id, UUID project, UUID run, UUID baseline, UUID revision, UUID result,
                OffsetDateTime date, boolean replay, boolean expired, ObjectNode view) {}

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public JsonNode run(UUID id) {
        UUID project = store.projectOf("run",id);
        var run = store.jdbc.sql("""
                SELECT r.*,EXISTS(SELECT 1 FROM invariant.execution_tasks t
                    WHERE (t.project_id,t.run_id)=(r.project_id,r.id) AND t.sample_phase='MEASURED') AS measured
                FROM invariant.runs r WHERE project_id=:project AND id=:run
                """)
                .param("project",project).param("run",id).query((rs,n) -> {
                    var view = JSON.createObjectNode().put("id",id.toString()).put("projectId",project.toString())
                            .put("mode",rs.getString("mode")).put("status",rs.getString("status")).put("verdict",rs.getString("verdict"))
                            .put("createdAt",time(rs,"created_at")).put("deadlineAt",time(rs,"deadline_at"))
                            .put("completedAt",time(rs,"completed_at")).put("baselineId",rs.getString("baseline_id"))
                            .put("environmentId",rs.getString("environment_id")).put("environmentVersion",rs.getInt("environment_revision_no"))
                            .put("commitSha",rs.getString("commit_sha")).put("reasonCode",rs.getString("reason_code"))
                            .put("measureLatency",rs.getBoolean("measured"));
                    view.set("testbed",json(rs,"declared_testbed"));
                    return view;
                }).single();
        // Only finalized counts are immutable. Live progress always comes from this PostgreSQL snapshot.
        JsonNode counts = run.path("completedAt").isNull() ? progress(project,id)
                : redis.terminalProgress(project,id,() -> progress(project,id));
        run.set("progress",counts);
        run.set("latency",latencyCounts(project,id));
        var agents = run.putArray("agents");
        store.jdbc.sql("""
                SELECT a.id,a.last_seen_at, CASE
                       WHEN a.revoked_at IS NOT NULL THEN 'REVOKED'
                       WHEN a.expires_at <= clock_timestamp() THEN 'EXPIRED'
                       WHEN a.last_seen_at IS NULL THEN 'AWAITING_HEARTBEAT'
                       WHEN a.last_seen_at <= clock_timestamp()-interval '45 seconds' THEN 'OFFLINE'
                       ELSE 'ONLINE' END AS state,
                       (SELECT count(*) FROM invariant.execution_tasks t
                        WHERE t.project_id=a.project_id AND t.run_id=:run AND t.lease_owner_id=a.id
                          AND t.lease_expires_at > clock_timestamp()) AS active
                FROM invariant.execution_agents a
                WHERE a.project_id=:project AND (a.scoped_run_id=:run OR EXISTS (
                    SELECT 1 FROM invariant.execution_attempts attempt JOIN invariant.execution_tasks t
                      ON (t.project_id,t.id)=(attempt.project_id,attempt.task_id)
                    WHERE attempt.project_id=a.project_id AND attempt.agent_id=a.id AND t.run_id=:run))
                ORDER BY a.id
                """).param("project",project).param("run",id).query((rs,n) -> agents.addObject()
                .put("id",rs.getString("id")).put("lastSeenAt",time(rs,"last_seen_at")).put("state",rs.getString("state"))
                .put("activeLeases",rs.getInt("active"))).list();
        return run;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Pagination.Page<JsonNode> list(String project, String mode, String status, String verdict,
                                           String commit, String take, String cursor, String session, UUID workspace) {
        UUID projectId = project == null ? null : ApiInput.id(project);
        if (projectId != null && !store.jdbc.sql("SELECT EXISTS (SELECT 1 FROM invariant.projects WHERE id=:id AND workspace_id=:workspace)")
                .param("id",projectId).param("workspace",workspace).query(Boolean.class).single()) {
            throw ApiError.notFound();
        }
        filter(mode, "mode", Set.of("CAPTURE","REPLAY"));
        filter(status, "status", Set.of("QUEUED","RUNNING","COMPLETED","ERROR"));
        filter(verdict, "verdict", Set.of("PASS","FAIL","ERROR","INCONCLUSIVE"));
        String sha = commit == null ? null : commit.toLowerCase(Locale.ROOT);
        if (sha != null && !sha.matches("[0-9a-f]{40}([0-9a-f]{24})?")) {
            throw ApiError.invalid("/commitSha","FULL_GIT_SHA_REQUIRED");
        }
        int limit = pagination.limit(take);
        String scope = "runs:" + session + ":" + workspace + ":" + projectId + ":" + mode + ":" + status + ":" + verdict + ":" + sha;
        var window = pagination.decode(cursor,scope);
        var query = store.jdbc.sql("""
                SELECT r.id,r.created_at FROM invariant.runs r JOIN invariant.projects p ON p.id=r.project_id
                WHERE p.workspace_id=:workspace AND (CAST(:project AS uuid) IS NULL OR r.project_id=:project)
                  AND (CAST(:mode AS text) IS NULL OR r.mode::text=:mode)
                  AND (CAST(:status AS text) IS NULL OR r.status::text=:status)
                  AND (CAST(:verdict AS text) IS NULL OR r.verdict::text=:verdict)
                  AND (CAST(:sha AS text) IS NULL OR r.commit_sha=:sha)
                """ + Pagination.conditions(window,"r"," AND ") + " ORDER BY r.created_at DESC,r.id DESC LIMIT :limit")
                .param("workspace",workspace).param("project",projectId).param("mode",mode).param("status",status).param("verdict",verdict)
                .param("sha",sha).param("limit",limit + 1);
        var rows = Pagination.bind(query,window).query((rs,n) -> new Pagination.Position(
                rs.getObject("created_at",OffsetDateTime.class),uuid(rs,"id"))).list();
        var page = pagination.page(rows,limit,window,scope,position -> position);
        return new Pagination.Page<>(page.items().stream().map(position -> run(position.id())).toList(),page.nextCursor());
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public JsonNode report(UUID id) {
        JsonNode run = run(id);
        if (run.path("completedAt").isNull()) {
            throw conflict("RUN_NOT_TERMINAL","Wait for the run to settle before exporting.");
        }
        var report = JSON.createObjectNode();
        report.set("run",run);
        var cases = report.putArray("results");
        // Use the same projection as the case screen so expired payloads and target secrets stay outside exports.
        store.jdbc.sql(CASE + " WHERE c.run_id=:id ORDER BY c.created_at,c.id")
                .param("id",id).query(RunReadService::map).list()
                .forEach(item -> cases.add(evidence(item)));
        return report;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public JsonNode overview(UUID project) {
        if (!store.jdbc.sql("SELECT EXISTS(SELECT 1 FROM invariant.projects WHERE id=:id)")
                .param("id",project).query(Boolean.class).single()) {
            throw ApiError.notFound();
        }
        var response = JSON.createObjectNode();
        var counts = response.putObject("verdictCounts").put("passCount",0).put("failCount",0)
                .put("errorCount",0).put("inconclusiveCount",0);
        store.jdbc.sql("""
                SELECT verdict,count(*) FROM invariant.runs WHERE project_id=:id AND mode='REPLAY'
                    AND verdict IS NOT NULL GROUP BY verdict
                """).param("id",project).query((rs,n) -> counts.put(
                rs.getString("verdict").toLowerCase(Locale.ROOT) + "Count",rs.getLong(2))).list();
        UUID latest = store.jdbc.sql("""
                SELECT id FROM invariant.runs WHERE project_id=:id AND mode='REPLAY'
                ORDER BY created_at DESC,id DESC LIMIT 1
                """).param("id",project).query(UUID.class).optional().orElse(null);
        if (latest == null) {
            response.putNull("latestReplay");
        } else {
            response.set("latestReplay", run(latest));
        }
        response.put("blockingFindingCount", latest == null ? 0 : store.jdbc.sql("""
                SELECT count(*) FROM invariant.findings WHERE project_id=:project AND run_id=:run AND severity='BREAKING'
                """).param("project",project).param("run",latest).query(Long.class).single());
        response.set("latency",latest == null ? latency(0,0) : response.path("latestReplay").path("latency"));
        return response;
    }

    private static void filter(String value, String field, Set<String> supported) {
        if (value != null && !supported.contains(value)) {
            throw ApiError.invalid("/" + field,"INVALID_FILTER");
        }
    }

    private JsonNode progress(UUID project, UUID run) {
        return store.jdbc.sql("""
                WITH case_counts AS (
                    SELECT c.id, count(t.id) AS tasks,
                        count(*) FILTER (WHERE t.state IN ('SUCCEEDED','TERMINAL_ERROR')) AS settled,
                        count(*) FILTER (WHERE t.state='SUCCEEDED') AS succeeded,
                        count(*) FILTER (WHERE t.state='TERMINAL_ERROR') AS errored,
                        count(*) FILTER (WHERE t.state='PENDING') AS pending,
                        count(*) FILTER (WHERE t.state='RUNNING') AS running,
                        count(*) FILTER (WHERE t.state='RETRY_WAIT') AS retry_wait
                    FROM invariant.run_cases c LEFT JOIN invariant.execution_tasks t
                      ON (t.project_id,t.run_id,t.run_case_id)=(c.project_id,c.run_id,c.id)
                    WHERE c.project_id=:project AND c.run_id=:run GROUP BY c.id
                )
                SELECT count(*) AS cases, count(*) FILTER (WHERE tasks > 0 AND tasks=settled) AS completed,
                    count(*) FILTER (WHERE tasks > 0 AND tasks=succeeded) AS successful,
                    count(*) FILTER (WHERE tasks=settled AND errored > 0) AS failed_cases,
                    sum(tasks) AS tasks, sum(succeeded) AS succeeded, sum(errored) AS errored,
                    sum(pending) AS pending, sum(running) AS running, sum(retry_wait) AS retry_wait
                FROM case_counts
                """).param("project",project).param("run",run).query((rs,n) -> {
            var progress = JSON.createObjectNode();
            progress.putObject("tasks").put("total",rs.getInt("tasks")).put("pending",rs.getInt("pending"))
                    .put("running",rs.getInt("running")).put("succeeded",rs.getInt("succeeded"))
                    .put("retryWait",rs.getInt("retry_wait")).put("terminalError",rs.getInt("errored"));
            progress.putObject("cases").put("total",rs.getInt("cases")).put("completed",rs.getInt("completed"))
                    .put("successful",rs.getInt("successful")).put("errored",rs.getInt("failed_cases"));
            return progress;
        }).single();
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public JsonNode result(UUID id) {
        return evidence(findCase(id));
    }

    private Case findCase(UUID id) {
        return store.jdbc.sql(CASE + " WHERE c.id=:id").param("id",id)
                .query(RunReadService::map).optional().orElseThrow(ApiError::notFound);
    }

    private record PreviewContext(JsonNode policy, JsonNode rules, JsonNode requestHeaders,
                                  JsonNode testbed, boolean mutation, String engine) {}

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public JsonNode previewPolicy(UUID id, JsonNode input) {
        Case item = findCase(id);
        var retained = item.replay() && !item.expired() ? evidence(item) : null;
        if (retained == null || !retained.has("baselineObservation") || !retained.has("runObservation")
                || retained.path("state").asString().equals("PENDING")) {
            throw conflict("POLICY_PREVIEW_UNAVAILABLE", "Preview requires a settled replay case with retained observations.");
        }
        ApiInput.object(input, "", "policy");
        if (!input.has("policy")) throw ApiError.invalid("/policy", "OBJECT_REQUIRED");
        var draft = FixtureValidator.normalizePolicy(input.get("policy"));
        var context = store.jdbc.sql("""
                SELECT f.comparison_policy,f.headers,p.rules,r.declared_testbed,t.is_mutation,r.comparison_engine_version
                FROM invariant.runs r
                JOIN invariant.redaction_policy_revisions p ON (p.project_id,p.id)=(r.project_id,r.redaction_revision_id)
                JOIN invariant.execution_tasks t ON (t.project_id,t.run_id)=(r.project_id,r.id)
                JOIN invariant.test_case_revisions f ON (f.project_id,f.id)=(t.project_id,t.fixture_revision_id)
                WHERE r.project_id=:project AND r.id=:run AND t.run_case_id=:case AND t.sample_index=0
                """).param("project",item.project()).param("run",item.run()).param("case",id)
                .query((row,n) -> new PreviewContext(json(row,"comparison_policy"),json(row,"rules"),
                        json(row,"headers"),json(row,"declared_testbed"),row.getBoolean("is_mutation"),
                        row.getString("comparison_engine_version"))).single();
        if (!DeterministicComparator.VERSION.equals(context.engine())) {
            throw conflict("POLICY_PREVIEW_UNAVAILABLE", "The original comparison engine is unavailable.");
        }
        var pinned = JSON.treeToValue(context.policy(),ComparisonPolicy.class);
        var proposed = JSON.treeToValue(draft,ComparisonPolicy.class);
        // A preview can only compare headers the original policy told the agent to capture.
        if (!pinned.comparedHeaders().containsAll(proposed.comparedHeaders())) {
            throw ApiError.invalid("/policy/comparedHeaders", "HEADER_NOT_CAPTURED");
        }
        var reference = RunEvidence.read(retained.get("baselineObservation"),pinned,context.rules(),context.requestHeaders());
        var observed = RunEvidence.read(retained.get("runObservation"),pinned,context.rules(),context.requestHeaders());
        var testbed = retained.path("observedTestbed");
        boolean equivalent = comparable(context.testbed(),testbed,context.mutation())
                && comparable(retained.path("baselineTestbed"),testbed,context.mutation());
        var schema = retained.get("schema");
        var evaluation = DeterministicComparator.evaluate(reference,observed,proposed,
                schema == null ? null : ResponseSchema.compile(schema),
                retained.path("schemaSource").asString().equals("INFERRED"),equivalent);
        return JSON.valueToTree(evaluation);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Pagination.Page<JsonNode> results(UUID run, String take, String cursor, String session, String severity) {
        UUID project = store.projectOf("run",run);
        if (severity != null && !java.util.Set.of("BREAKING","WARNING","INFO","INCONCLUSIVE").contains(severity)) {
            throw ApiError.invalid("/severity","INVALID_SEVERITY");
        }
        String scope = session + ":results:" + run + ":" + severity;
        int limit = pagination.limit(take);
        var window = pagination.decode(cursor,scope);
        var query = store.jdbc.sql(CASE + " WHERE c.project_id=:project AND c.run_id=:run "
                + (severity == null ? "" : """
                AND EXISTS (SELECT 1 FROM invariant.findings fi WHERE (fi.project_id,fi.run_case_id)=(c.project_id,c.id)
                    AND fi.severity=CAST(:severity AS invariant.finding_severity))
                """) + Pagination.conditions(window,"c"," AND ") + " ORDER BY c.created_at DESC,c.id DESC LIMIT :limit")
                .param("project",project).param("run",run).param("limit",limit + 1);
        if (severity != null) {
            query.param("severity",severity);
        }
        var page = pagination.page(Pagination.bind(query,window).query(RunReadService::map).list(),
                limit,window,scope,row -> new Pagination.Position(row.date(),row.id()));
        return new Pagination.Page<>(page.items().stream().map(this::evidence).toList(),page.nextCursor());
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Pagination.Page<JsonNode> baselineResults(UUID baseline, String take, String cursor, String session) {
        UUID project = store.projectOf("baseline",baseline);
        int limit = pagination.limit(take);
        String scope = session + ":baseline-results:" + baseline;
        var window = pagination.decode(cursor,scope);
        var query = store.jdbc.sql(CASE + """
                WHERE c.project_id=:project AND r.baseline_id=:baseline AND r.mode='CAPTURE'
                """ + Pagination.conditions(window,"c"," AND ") + " ORDER BY c.created_at DESC,c.id DESC LIMIT :limit")
                .param("project",project).param("baseline",baseline).param("limit",limit+1);
        var page = pagination.page(Pagination.bind(query,window).query(RunReadService::map).list(),
                limit,window,scope,row -> new Pagination.Position(row.date(),row.id()));
        return new Pagination.Page<>(page.items().stream().map(row -> evidence(row,true)).toList(),page.nextCursor());
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public JsonNode baselineResult(UUID baseline, UUID subject, boolean fixture) {
        UUID project = store.projectOf("baseline",baseline);
        var row = store.jdbc.sql(CASE + """
                WHERE c.project_id=:project AND r.baseline_id=:baseline AND r.mode='CAPTURE'
                """ + (fixture ? " AND c.test_case_id=:id" : " AND c.id=:id"))
                .param("project",project).param("baseline",baseline).param("id",subject)
                .query(RunReadService::map).optional().orElseThrow(ApiError::notFound);
        return evidence(row,true);
    }

    private JsonNode evidence(Case c) {
        return evidence(c,false);
    }

    private JsonNode evidence(Case c, boolean snapshot) {
        ObjectNode view = c.view();
        JsonNode observed = null;
        if (c.result() != null && !c.expired()) {
            observed = store.jdbc.sql("""
                    SELECT o.*,tr.http_status,tr.body_state,tr.elapsed_ms,tr.evidence_complete
                    FROM invariant.task_observations o JOIN invariant.task_results tr
                      ON (tr.project_id,tr.id)=(o.project_id,o.task_result_id)
                    WHERE o.project_id=:project AND o.task_result_id=:id
                    """).param("project",c.project()).param("id",c.result()).query((rs,n) -> {
                view.set("observedTestbed",json(rs,"observed_testbed"));
                var issues = view.putArray("evidenceIssues");
                for (JsonNode issue : json(rs,"evidence_issues")) {
                    if (!issue.path("code").asString().startsWith("REMOVED_")) {
                        issues.add(issue);
                    }
                }
                view.put("evidenceComplete",rs.getBoolean("evidence_complete"));
                return RunEvidence.observation(rs);
            }).optional().orElse(null);
        }
        if (snapshot && (observed == null || c.expired())) {
            // Approved observations have a separate lifetime from the associated capture run.
            observed = store.jdbc.sql("""
                    SELECT o.*,tr.http_status,tr.body_state,tr.elapsed_ms,tr.evidence_complete
                    FROM invariant.baseline_observations o JOIN invariant.task_results tr
                      ON (tr.project_id,tr.id)=(o.project_id,o.task_result_id)
                    WHERE o.project_id=:project AND o.baseline_id=:baseline AND o.capture_case_id=:case
                      AND o.task_result_id=:result
                    """).param("project",c.project()).param("baseline",c.baseline()).param("case",c.id())
                    .param("result",c.result()).query((rs,n) -> {
                        view.set("observedTestbed",json(rs,"observed_testbed"));
                        view.put("evidenceComplete",rs.getBoolean("evidence_complete"));
                        return RunEvidence.observation(rs);
                    }).optional().orElse(null);
        }
        JsonNode reference = null;
        if (c.replay() && !c.expired()) {
            reference = store.jdbc.sql("""
                    SELECT o.*,tr.http_status,tr.body_state,tr.elapsed_ms FROM invariant.baseline_observations o
                    JOIN invariant.run_cases source ON (source.project_id,source.id)=(o.project_id,o.capture_case_id)
                    JOIN invariant.task_results tr ON (tr.project_id,tr.id)=(o.project_id,o.task_result_id)
                    WHERE o.project_id=:project AND o.baseline_id=:baseline AND source.fixture_revision_id=:revision
                    """).param("project",c.project()).param("baseline",c.baseline()).param("revision",c.revision())
                    .query((rs,n) -> {
                        view.set("baselineTestbed",json(rs,"observed_testbed"));
                        return RunEvidence.observation(rs);
                    }).optional().orElse(null);
        }
        if (reference != null) {
            view.set("baselineObservation",reference);
        }
        if (observed != null) {
            view.set("runObservation",observed);
        }
        JsonNode shape = c.replay() ? reference : observed;
        if (!view.has("schema") && shape != null && shape.path("bodyState").asString().equals("JSON")) {
            view.put("schemaSource","INFERRED");
        }
        view.put("evidenceState", observed != null ? "AVAILABLE" : c.expired() && c.result() != null ? "EXPIRED" : "MISSING");
        if (!view.has("latency")) {
            view.set("latency",latency(reference == null ? 0 : 1,observed == null ? 0 : 1));
        }
        var findings = view.putArray("findings");
        store.jdbc.sql("""
                SELECT f.*,p.expected,p.actual FROM invariant.findings f LEFT JOIN invariant.finding_payloads p
                  ON (p.project_id,p.finding_id)=(f.project_id,f.id)
                WHERE f.project_id=:project AND f.run_case_id=:id ORDER BY f.rule_id,f.pointer,f.reason_code,f.id
                """).param("project",c.project()).param("id",c.id()).query((rs,n) -> {
            var finding = findings.addObject().put("id",rs.getString("id")).putObject("finding")
                    .put("ruleId",rs.getString("rule_id")).put("severity",rs.getString("severity"))
                    .put("pointer",rs.getString("pointer")).put("reason",rs.getString("reason_code"));
            if (!c.expired()) {
                for (String key : new String[]{"expected","actual"}) {
                    JsonNode value = json(rs,key);
                    if (value != null) {
                        finding.set(key,value);
                    }
                }
            }
            return finding;
        }).list();
        var attempts = view.putArray("attempts");
        store.jdbc.sql("""
                SELECT a.*,t.sample_index FROM invariant.execution_attempts a JOIN invariant.execution_tasks t
                  ON (t.project_id,t.id)=(a.project_id,a.task_id)
                WHERE t.project_id=:project AND t.run_case_id=:id ORDER BY t.sample_index,a.attempt_number
                """).param("project",c.project()).param("id",c.id()).query((rs,n) -> {
            String state = rs.getString("state");
            var attempt = attempts.addObject().put("taskId",rs.getString("task_id")).put("sampleIndex",rs.getInt("sample_index"))
                    .put("attemptNumber",rs.getInt("attempt_number")).put("correlationId",rs.getString("correlation_id"))
                    .put("agentId",rs.getString("agent_id")).put("startedAt",time(rs,"started_at"))
                    .put("state",state).put("leaseVersion",rs.getLong("lease_version"))
                    .put("source",state.equals("OBSERVED") ? "TARGET" : state.equals("LEASE_LOST") ? "CONTROL_PLANE" : "EXECUTOR");
            Integer duration = rs.getObject("duration_ms",Integer.class);
            if (duration != null) {
                attempt.put("durationMs",duration);
            }
            for (String[] fields : new String[][]{{"completedAt",time(rs,"completed_at")},
                    {"reasonCode",rs.getString("reason_code")},{"requestState",rs.getString("request_state")}}) {
                if (fields[1] != null) {
                    attempt.put(fields[0],fields[1]);
                }
            }
            return attempt;
        }).list();
        return view;
    }

    private static Case map(ResultSet rs, int n) throws SQLException {
        String taskState = rs.getString("state");
        var result = JSON.createObjectNode().put("id",rs.getString("id")).put("runId",rs.getString("run_id"))
                .put("baselineId",rs.getString("baseline_id"))
                .put("createdAt",time(rs,"created_at")).put("testCaseId",rs.getString("test_case_id"))
                .put("fixtureRevisionId",rs.getString("fixture_revision_id"))
                .put("comparisonPolicyRevisionId",rs.getString("comparison_policy_revision_id"))
                .put("redactionPolicyRevisionId",rs.getString("redaction_revision_id")).put("name",rs.getString("name"))
                .put("mandatory",rs.getBoolean("is_mandatory"))
                .put("diagnosisStatus",!rs.getBoolean("diagnosis_enabled") || !rs.getString("mode").equals("REPLAY")
                        ? "DISABLED" : rs.getBoolean("expired") ? "INSUFFICIENT_EVIDENCE"
                        : java.util.Objects.requireNonNullElse(rs.getString("diagnosis_state"),"NOT_REQUESTED"))
                .put("state",taskState.equals("SUCCEEDED") || taskState.equals("TERMINAL_ERROR") ? taskState : "PENDING");
        JsonNode measured = json(rs,"latency_summary");
        if (measured != null) {
            result.set("latency",measured);
        }
        String verdict = rs.getString("case_verdict");
        if (verdict != null) {
            result.put("verdict",verdict);
        }
        JsonNode schema = json(rs,"explicit_schema");
        result.put("schemaSource",schema == null ? "NONE" : "EXPLICIT");
        if (schema != null) {
            result.set("schema",schema);
        }
        result.set("comparisonPolicy",json(rs,"comparison_policy"));
        return new Case(uuid(rs,"id"),uuid(rs,"project_id"),uuid(rs,"run_id"),uuid(rs,"baseline_id"),
                uuid(rs,"fixture_revision_id"),uuid(rs,"task_result"),rs.getObject("created_at",OffsetDateTime.class),
                rs.getString("mode").equals("REPLAY"),rs.getBoolean("expired"),result);
    }

    private JsonNode latencyCounts(UUID project, UUID run) {
        return store.jdbc.sql("""
                SELECT count(*) FILTER (WHERE latency_summary->>'status'='COMPARABLE') AS comparable,
                       count(latency_summary) AS measured
                FROM invariant.run_cases WHERE project_id=:project AND run_id=:run
                """).param("project",project).param("run",run).query((row,n) -> {
            int comparable = row.getInt("comparable");
            int measured = row.getInt("measured");
            return latency(0,0).put("status",comparable > 0 ? "COMPARABLE" : measured > 0 ? "BASIC" : "UNAVAILABLE")
                    .put("comparableCaseCount",comparable).put("measuredCaseCount",measured);
        })
                .single();
    }

    JsonNode trends(UUID project, UUID fixture) {
        if (!store.jdbc.sql("SELECT EXISTS(SELECT 1 FROM invariant.projects WHERE id=:id)")
                .param("id",project).query(Boolean.class).single()) {
            throw ApiError.notFound();
        }
        var response = JSON.createObjectNode();
        var points = response.putArray("points");
        store.jdbc.sql("""
                SELECT c.id,c.test_case_id,c.fixture_revision_id,f.name,c.latency_summary,
                       r.id AS run_id,r.completed_at,r.baseline_id,r.environment_id
                FROM invariant.run_cases c JOIN invariant.runs r ON (r.project_id,r.id)=(c.project_id,c.run_id)
                JOIN invariant.test_case_revisions f ON (f.project_id,f.id)=(c.project_id,c.fixture_revision_id)
                WHERE c.project_id=:project AND r.mode='REPLAY' AND r.completed_at IS NOT NULL
                  AND c.latency_summary->>'status'='COMPARABLE'
                  AND (CAST(:fixture AS uuid) IS NULL OR c.test_case_id=:fixture)
                ORDER BY r.completed_at DESC,c.id LIMIT 50
                """).param("project",project).param("fixture",fixture).query((row,n) -> {
            var point = points.addObject().put("resultId",row.getString("id")).put("name",row.getString("name"))
                    .put("testCaseId",row.getString("test_case_id")).put("fixtureRevisionId",row.getString("fixture_revision_id"))
                    .put("runId",row.getString("run_id")).put("completedAt",time(row,"completed_at"))
                    .put("baselineId",row.getString("baseline_id")).put("environmentId",row.getString("environment_id"));
            return point.set("latency",json(row,"latency_summary"));
        }).list();
        return response;
    }

    private static ObjectNode latency(int baseline, int candidate) {
        return JSON.createObjectNode().put("status",candidate == 0 && baseline == 0 ? "UNAVAILABLE" : "BASIC")
                .put("baselineSampleCount",baseline).put("candidateSampleCount",candidate);
    }
}
