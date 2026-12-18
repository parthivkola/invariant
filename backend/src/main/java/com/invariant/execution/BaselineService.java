package com.invariant.execution;

import static com.invariant.execution.ExecutionStore.*;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Locale;
import java.util.UUID;

import com.invariant.api.ApiError;
import com.invariant.api.ApiInput;
import com.invariant.api.EntityTag;
import com.invariant.api.Pagination;
import com.invariant.comparison.DeterministicComparator;
import com.invariant.project.ProjectService;
import com.invariant.project.WorkspaceLimits;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

@Service
class BaselineService {
    private static final String VIEW = """
            SELECT b.*, r.id AS run_id, r.environment_id, r.environment_revision_no, r.commit_sha,
                r.declared_testbed, r.status AS run_status,
                (SELECT count(*) FROM invariant.run_cases c WHERE (c.project_id,c.run_id)=(r.project_id,r.id)) AS cases,
                (b.state <> 'DRAFT' OR (r.status='COMPLETED' AND NOT EXISTS (
                    SELECT 1 FROM invariant.run_evidence_retention e
                    WHERE (e.project_id,e.run_id)=(r.project_id,r.id) AND e.purge_after <= clock_timestamp()
                ) AND NOT EXISTS (
                    SELECT 1 FROM invariant.run_cases c
                    JOIN invariant.test_case_revisions f ON (f.project_id,f.id)=(c.project_id,c.fixture_revision_id)
                    JOIN invariant.execution_tasks t ON (t.project_id,t.run_case_id)=(c.project_id,c.id)
                    LEFT JOIN invariant.task_results tr ON (tr.project_id,tr.task_id)=(t.project_id,t.id)
                    LEFT JOIN invariant.task_observations o ON (o.project_id,o.task_result_id)=(tr.project_id,tr.id)
                    WHERE (c.project_id,c.run_id)=(r.project_id,r.id) AND f.is_mandatory AND t.sample_phase='FUNCTIONAL'
                      AND (t.state <> 'SUCCEEDED' OR tr.evidence_complete IS DISTINCT FROM true OR o.task_result_id IS NULL)
                ))) AS complete
            FROM invariant.baseline_revisions b JOIN invariant.runs r
              ON (r.project_id,r.baseline_id)=(b.project_id,b.id) AND r.mode='CAPTURE'
            """;
    private final ExecutionStore store;
    private final ProjectService projects;
    private final Pagination pagination;
    private final DiagnosticEvidence evidence;
    private final WorkspaceLimits workspaceLimits;

    BaselineService(ExecutionStore store, ProjectService projects, Pagination pagination, DiagnosticEvidence evidence,
                    WorkspaceLimits workspaceLimits) {
        this.store = store;
        this.projects = projects;
        this.pagination = pagination;
        this.evidence = evidence;
        this.workspaceLimits = workspaceLimits;
    }

    record Baseline(UUID id, OffsetDateTime created, ObjectNode body, String etag) {}
    record Environment(int version, int timeout, int concurrency) {}
    record ReplaySource(String state, UUID capture, UUID policy, String engine) {}

    Baseline read(UUID id) {
        return store.jdbc.sql(VIEW + " WHERE b.id=:id").param("id", id)
                .query((row, n) -> map(row)).optional().orElseThrow(ApiError::notFound);
    }

    UUID replayProject(UUID baseline, UUID workspace, CiTokens.Actor actor) {
        // Resolve ownership before loading any foreign baseline state or capture aggregates.
        String owner = actor == null ? "p.workspace_id" : "b.project_id";
        UUID scope = actor == null ? workspace : actor.project();
        return store.jdbc.sql("""
                SELECT b.project_id FROM invariant.baseline_revisions b
                JOIN invariant.projects p ON p.id=b.project_id
                WHERE b.id=:baseline AND %s=:scope
                """.formatted(owner))
                .param("baseline", baseline).param("scope", scope)
                .query(UUID.class).optional().orElseThrow(ApiError::notFound);
    }

    Pagination.Page<JsonNode> list(UUID project, String take, String cursor, String session) {
        projects.read(project);
        int limit = pagination.limit(take);
        String scope = "baselines:" + project + ":" + session;
        var window = pagination.decode(cursor, scope);
        var query = store.jdbc.sql(VIEW + " WHERE b.project_id=:project "
                        + Pagination.conditions(window, "b", " AND ")
                        + " ORDER BY b.created_at DESC,b.id DESC LIMIT :limit")
                .param("project", project).param("limit", limit + 1);
        var page = pagination.page(Pagination.bind(query, window).query((rs, n) -> map(rs)).list(), limit,
                window, scope, item -> new Pagination.Position(item.created(), item.id()));
        return new Pagination.Page<>(page.items().stream().<JsonNode>map(Baseline::body).toList(), page.nextCursor());
    }

    @Transactional
    public JsonNode schedule(UUID project, String member, String key, JsonNode input, boolean replay, UUID ci) {
        String kind = ci == null ? "MEMBER" : "CI";
        String principal = ci == null ? member : ci.toString();
        String targetField = replay ? "candidateEnvironmentId" : "environmentId";
        if (replay) {
            ApiInput.object(input, "", targetField, "baselineRevisionId", "commitSha", "testbed", "evidenceRefs", "measureLatency");
        } else {
            ApiInput.object(input, "", targetField, "commitSha", "testbed", "measureLatency");
        }
        UUID environment = inputId(input, targetField);
        UUID baseline = replay ? inputId(input, "baselineRevisionId") : UUID.randomUUID();
        String commit = ApiInput.text(input.path("commitSha"), "/commitSha", true).toLowerCase(Locale.ROOT);
        if (!commit.matches("[0-9a-f]{40}([0-9a-f]{24})?")) {
            throw ApiError.invalid("/commitSha", "FULL_GIT_SHA_REQUIRED");
        }
        ObjectNode conditions = testbed(input.path("testbed"));
        ObjectNode request = JSON.createObjectNode().put(targetField, environment.toString()).put("commitSha", commit);
        request.set("testbed", conditions);
        boolean measurement = input.has("measureLatency")
                && ApiInput.flag(input.path("measureLatency"), "/measureLatency");
        // Preserve receipts issued before measurement was introduced.
        if (measurement) {
            request.put("measureLatency", true);
        }
        var refs = DiagnosticEvidence.refs(input.path("evidenceRefs"));
        if (!refs.isEmpty()) {
            request.set("evidenceRefs",JSON.valueToTree(refs));
        }
        if (replay) {
            request.put("baselineRevisionId", baseline.toString());
        }
        projects.lock(project);
        String operation = replay ? "schedule-replay" : "schedule-capture";
        Receipt receipt = store.receipt(project, principal, kind, operation, key, request);
        if (receipt != null) {
            return receipt.body();
        }
        boolean limitedWorkspace = workspaceLimits.requireRunCapacity(project);
        var settings = projects.read(project).view().settings();
        Environment target = environment(project, environment, replay);
        int concurrency = Math.min(settings.concurrency(), target.concurrency());
        if (conditions.path("concurrency").asInt(1) > concurrency) {
            throw ApiError.invalid("/testbed/concurrency", "EXCEEDS_EXECUTION_LIMIT");
        }

        UUID policy = settings.redactionPolicyRevisionId();
        String engine = DeterministicComparator.VERSION;
        UUID capture = null;
        if (replay) {
            var source = store.jdbc.sql("""
                    SELECT b.state, r.id, r.redaction_revision_id, r.comparison_engine_version
                    FROM invariant.baseline_revisions b JOIN invariant.runs r
                      ON (r.project_id,r.baseline_id)=(b.project_id,b.id) AND r.mode='CAPTURE'
                    WHERE b.project_id=:project AND b.id=:baseline
                    """).param("project", project).param("baseline", baseline)
                    .query((row, n) -> new ReplaySource(row.getString("state"), uuid(row, "id"),
                            uuid(row, "redaction_revision_id"), row.getString("comparison_engine_version")))
                    .optional().orElseThrow(ApiError::notFound);
            if (!source.state().equals("APPROVED")) {
                throw conflict("BASELINE_UNAVAILABLE", "Select an approved baseline.");
            }
            capture = source.capture();
            policy = source.policy();
            engine = source.engine();
        } else {
            store.jdbc.sql("""
                    INSERT INTO invariant.baseline_revisions (project_id,id,previous_baseline_id)
                    VALUES (:project,:id,:previous)
                    """).param("project", project).param("id", baseline)
                    .param("previous", projects.read(project).view().currentApprovedBaselineId()).update();
        }

        UUID run = UUID.randomUUID();
        store.jdbc.sql("""
                INSERT INTO invariant.runs
                   (project_id,id,baseline_id,mode,environment_id,environment_revision_no,redaction_revision_id,
                    comparison_engine_version,member_subject,ci_identity_id,commit_sha,declared_testbed,timeout_ms,concurrency,
                    response_cap_bytes,retention_days,mutations_enabled,latency_gate_enabled,deadline_at)
                VALUES (:project,:run,:baseline,CAST(:mode AS invariant.execution_mode),:environment,:version,
                   :policy,:engine,:member,:ci,:commit,CAST(:testbed AS jsonb),:timeout,:concurrency,:cap,:retention,
                   :mutations,:gate,now()+interval '15 minutes')
                """).param("project", project).param("run", run).param("baseline", baseline)
                .param("mode", replay ? "REPLAY" : "CAPTURE").param("environment", environment)
                .param("version", target.version()).param("policy", policy).param("engine", engine)
                .param("member", member).param("ci",ci).param("commit", commit).param("testbed", JSON.writeValueAsString(conditions))
                .param("timeout", Math.min(settings.timeoutMs(), target.timeout())).param("concurrency", concurrency)
                .param("cap", settings.responseCapBytes()).param("retention", settings.retentionDays())
                .param("mutations", settings.mutationsEnabled()).param("gate", settings.latencyGateEnabled()).update();

        pinCases(project, run, capture, policy, settings.mutationsEnabled(), conditions,
                measurement || settings.latencyGateEnabled(), limitedWorkspace);
        evidence.attach(project, run, commit, principal, kind, refs);
        ObjectNode response = JSON.createObjectNode().put("runId", run.toString());
        if (!replay) {
            response.put("baselineId", baseline.toString());
        }
        store.save(project, principal, kind, operation, key, request, 202, response, null, run);
        return response;
    }

    private void pinCases(UUID project, UUID run, UUID capture, UUID policy, boolean mutations, JsonNode conditions,
                          boolean measurement, boolean limitedWorkspace) {
        // Captures select from current configuration under the project lock. Replays use the frozen manifest.
        if (capture == null) {
            store.jdbc.sql("""
                    INSERT INTO invariant.run_cases (project_id,run_id,id,test_case_id,fixture_revision_id)
                    SELECT f.project_id,:run,gen_random_uuid(),f.id,v.id
                    FROM invariant.test_cases f
                    JOIN LATERAL (SELECT * FROM invariant.test_case_revisions v
                        WHERE (v.project_id,v.test_case_id)=(f.project_id,f.id)
                        ORDER BY revision_no DESC LIMIT 1) v ON true
                    JOIN invariant.redaction_policy_revisions rp ON rp.project_id=f.project_id AND rp.id=:policy
                    WHERE f.project_id=:project AND f.retired_at IS NULL
                      AND (:mutations OR v.method IN ('GET','HEAD','OPTIONS'))
                      AND NOT EXISTS (
                          SELECT 1 FROM jsonb_array_elements_text(rp.rules->'removeHeaders') name
                          WHERE jsonb_exists(v.comparison_policy->'comparedHeaders',lower(name))
                      )
                    """).param("run", run).param("project", project).param("policy", policy)
                    .param("mutations", mutations).update();
        } else {
            store.jdbc.sql("""
                    INSERT INTO invariant.run_cases (project_id,run_id,id,test_case_id,fixture_revision_id)
                    SELECT project_id,:run,gen_random_uuid(),test_case_id,fixture_revision_id
                    FROM invariant.run_cases WHERE project_id=:project AND run_id=:capture
                    """).param("run", run).param("project", project).param("capture", capture).update();
        }
        var suite = store.jdbc.sql("""
                SELECT count(*) FILTER (WHERE f.is_mandatory), bool_or(f.method NOT IN ('GET','HEAD','OPTIONS')), count(*)
                FROM invariant.run_cases c JOIN invariant.test_case_revisions f
                  ON (f.project_id,f.id)=(c.project_id,c.fixture_revision_id)
                WHERE c.project_id=:project AND c.run_id=:run
                """).param("project", project).param("run", run)
                .query((rs, n) -> new long[]{rs.getLong(1), rs.getBoolean(2) ? 1 : 0, rs.getLong(3)}).single();
        if (limitedWorkspace && suite[2] > 500) {
            throw ApiError.invalid("", "WORKSPACE_CASE_LIMIT");
        }
        if (suite[0] == 0) {
            throw ApiError.invalid("", "MANDATORY_FIXTURE_REQUIRED");
        }
        if (suite[1] != 0 && (!mutations || !isolated(conditions))) {
            throw ApiError.invalid("/testbed", "MUTATION_ISOLATION_REQUIRED");
        }
        store.jdbc.sql("""
                INSERT INTO invariant.execution_tasks
                  (project_id,id,run_id,run_case_id,fixture_revision_id,sample_index,is_mutation,state,terminal_reason_code)
                SELECT c.project_id,gen_random_uuid(),c.run_id,c.id,c.fixture_revision_id,0,
                    f.method NOT IN ('GET','HEAD','OPTIONS'),
                    (CASE WHEN source.missing THEN 'TERMINAL_ERROR' ELSE 'PENDING' END)::invariant.task_state,
                    CASE WHEN source.missing THEN 'OPTIONAL_REFERENCE_MISSING' END
                FROM invariant.run_cases c JOIN invariant.test_case_revisions f
                  ON (f.project_id,f.id)=(c.project_id,c.fixture_revision_id)
                CROSS JOIN LATERAL (SELECT CAST(:capture AS uuid) IS NOT NULL AND NOT f.is_mandatory
                    AND NOT EXISTS (SELECT 1 FROM invariant.baseline_observations o JOIN invariant.run_cases cc
                      ON (cc.project_id,cc.id)=(o.project_id,o.capture_case_id)
                      WHERE o.project_id=c.project_id AND o.capture_run_id=:capture AND cc.fixture_revision_id=f.id)
                    AS missing) source
                WHERE c.project_id=:project AND c.run_id=:run
                """).param("project", project).param("run", run).param("capture", capture).update();
        if (measurement) {
            // Keep the functional observation at index zero for all existing snapshots and clients.
            store.jdbc.sql("""
                    INSERT INTO invariant.execution_tasks
                        (project_id,id,run_id,run_case_id,fixture_revision_id,sample_index,sample_phase,is_mutation)
                    SELECT t.project_id,gen_random_uuid(),t.run_id,t.run_case_id,t.fixture_revision_id,sample,
                           (CASE WHEN sample=1 THEN 'WARM_UP' ELSE 'MEASURED' END)::invariant.sample_phase,false
                    FROM invariant.execution_tasks t CROSS JOIN generate_series(1,:last) sample
                    WHERE t.project_id=:project AND t.run_id=:run AND t.sample_index=0
                      AND NOT t.is_mutation AND t.state='PENDING'
                    """).param("project",project).param("run",run).param("last",LatencyRollups.SAMPLE_COUNT + 1).update();
        }
        store.jdbc.sql("""
                INSERT INTO invariant.outbox_events (project_id,id,run_id,kind,task_id)
                SELECT project_id,gen_random_uuid(),run_id,
                    (CASE WHEN state='PENDING' THEN 'TASK_DISPATCH' ELSE 'TASK_TERMINAL_ERROR' END)::invariant.outbox_kind,id
                FROM invariant.execution_tasks WHERE project_id=:project AND run_id=:run
                """).param("project", project).param("run", run).update();
    }

    private Environment environment(UUID project, UUID id, boolean replay) {
        return store.jdbc.sql("""
                SELECT v.revision_no, v.role, COALESCE(v.timeout_ms,2147483647) AS timeout,
                       COALESCE(v.concurrency,10) AS concurrency, e.retired_at
                FROM invariant.environments e JOIN invariant.environment_revisions v
                  ON (v.project_id,v.environment_id)=(e.project_id,e.id)
                WHERE e.project_id=:project AND e.id=:id ORDER BY v.revision_no DESC LIMIT 1
                """).param("project", project).param("id", id).query((rs, n) -> {
            if (rs.getObject("retired_at") != null || !rs.getString("role").equals(replay ? "CANDIDATE" : "KNOWN_GOOD")) {
                throw conflict("ENVIRONMENT_INELIGIBLE", "Select an active environment with the required role.");
            }
            return new Environment(rs.getInt("revision_no"), rs.getInt("timeout"), rs.getInt("concurrency"));
        }).optional().orElseThrow(ApiError::notFound);
    }

    @Transactional
    public Write approve(UUID id, String member, String key, String etag, JsonNode input) {
        UUID project = store.projectOf("baseline", id);
        projects.lock(project);
        ApiInput.object(input, "", "name", "rationale", "confirmed");
        String name = ApiInput.text(input.path("name"), "/name", true).strip();
        String rationale = ApiInput.text(input.path("rationale"), "/rationale", true).strip();
        if (!ApiInput.flag(input.path("confirmed"), "/confirmed")) {
            throw ApiError.invalid("/confirmed", "EXPLICIT_APPROVAL_REQUIRED");
        }
        ObjectNode request = JSON.createObjectNode().put("name",name).put("rationale",rationale).put("confirmed",true);
        String operation = "approve:" + id;
        Receipt retry = store.receipt(project, member, operation, key, request);
        if (retry != null) {
            return new Write(retry.body(), retry.etag());
        }
        Baseline draft = read(id);
        EntityTag.require(etag, draft.etag());
        if (!draft.body().path("approvalStatus").asString().equals("DRAFT")
                || !draft.body().path("mandatoryEvidenceComplete").asBoolean()) {
            throw conflict("BASELINE_NOT_APPROVABLE", "A completed capture with usable mandatory evidence is required.");
        }
        String nameKey = name.toLowerCase(Locale.ROOT);
        if (store.jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM invariant.baseline_revisions WHERE project_id=:project AND name_key=:name)
                """).param("project", project).param("name", nameKey).query(Boolean.class).single()) {
            throw ApiError.invalid("/name", "BASELINE_NAME_CONFLICT");
        }
        UUID run = UUID.fromString(draft.body().path("captureRunId").asString());
        store.jdbc.sql("""
                SELECT run_id FROM invariant.run_evidence_retention
                WHERE project_id=:project AND run_id=:run FOR UPDATE
                """).param("project", project).param("run", run).query(UUID.class).optional()
                .orElseThrow(() -> conflict("BASELINE_NOT_APPROVABLE", "The capture evidence is no longer available."));
        // Copy usable evidence before the approval transition. PostgreSQL checks mandatory coverage at that transition.
        store.jdbc.sql("""
                INSERT INTO invariant.baseline_observations
                  (project_id,baseline_id,capture_run_id,capture_case_id,task_result_id,selected_headers,
                   normalized_body,effective_schema,observed_testbed,evidence_issues)
                SELECT tr.project_id,:id,tr.run_id,tr.run_case_id,tr.id,o.selected_headers,o.normalized_body,
                       o.effective_schema,o.observed_testbed,o.evidence_issues
                FROM invariant.task_results tr JOIN invariant.task_observations o
                  ON (o.project_id,o.task_result_id)=(tr.project_id,tr.id)
                JOIN invariant.execution_tasks t ON (t.project_id,t.id)=(tr.project_id,tr.task_id)
                WHERE tr.project_id=:project AND tr.run_id=:run AND tr.evidence_complete AND t.sample_phase='FUNCTIONAL'
                """).param("id", id).param("project", project).param("run", run).update();
        int approvedRows = store.jdbc.sql("""
                UPDATE invariant.baseline_revisions SET state='APPROVED', row_version=row_version+1,
                    name=:name,name_key=:nameKey,approved_by=:member,rationale=:rationale,approved_at=clock_timestamp()
                WHERE project_id=:project AND id=:id AND EXISTS (
                    SELECT 1 FROM invariant.run_evidence_retention e
                    WHERE e.project_id=:project AND e.run_id=:run AND e.purge_after > clock_timestamp()
                )
                """).param("project", project).param("id", id).param("run", run).param("name", name)
                .param("nameKey", nameKey).param("member", member).param("rationale", rationale).update();
        if (approvedRows != 1) {
            // Roll back copies if evidence expires during approval.
            throw conflict("BASELINE_NOT_APPROVABLE", "The capture evidence is no longer available.");
        }
        Baseline approved = read(id);
        store.save(project, member, operation, key, request, 200, approved.body(), approved.etag(), run);
        return new Write(approved.body(), approved.etag());
    }

    @Transactional
    public String retire(UUID id, String etag) {
        UUID project = store.projectOf("baseline", id);
        projects.lock(project);
        Baseline baseline = read(id);
        EntityTag.require(etag, baseline.etag());
        if (!baseline.body().path("approvalStatus").asString().equals("APPROVED")) {
            throw conflict("BASELINE_UNAVAILABLE", "Only an approved baseline can be retired.");
        }
        store.jdbc.sql("""
                UPDATE invariant.baseline_revisions SET state='RETIRED', row_version=row_version+1,
                    retired_at=clock_timestamp() WHERE project_id=:project AND id=:id
                """).param("id", id).param("project", project).update();
        return read(id).etag();
    }

    private static Baseline map(ResultSet row) throws SQLException {
        UUID id = uuid(row, "id");
        ObjectNode view = JSON.createObjectNode().put("id", id.toString())
                .put("projectId", row.getString("project_id")).put("createdAt", time(row, "created_at"))
                .put("captureRunId", row.getString("run_id")).put("name", row.getString("name"))
                .put("approvalStatus", row.getString("state")).put("environmentId", row.getString("environment_id"))
                .put("environmentVersion", row.getInt("environment_revision_no")).put("commitSha", row.getString("commit_sha"))
                .put("caseCount", row.getInt("cases")).put("mandatoryEvidenceComplete", row.getBoolean("complete"))
                .put("previousBaselineId", row.getString("previous_baseline_id")).put("approvedBy", row.getString("approved_by"))
                .put("approvedAt", time(row, "approved_at")).put("rationale", row.getString("rationale"));
        view.set("testbed", json(row, "declared_testbed"));
        // Crossing the retention cutoff changes the approval representation even before a purge.
        String etag = EntityTag.of(id, row.getLong("row_version"));
        if (view.path("approvalStatus").asString().equals("DRAFT")) {
            etag = etag.substring(0, etag.length() - 1) + ":" + row.getBoolean("complete") + "\"";
        }
        return new Baseline(id, row.getObject("created_at", OffsetDateTime.class), view, etag);
    }
}
