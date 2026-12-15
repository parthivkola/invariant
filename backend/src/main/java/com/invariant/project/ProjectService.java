package com.invariant.project;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import com.invariant.api.ApiError;
import com.invariant.api.ApiInput;
import com.invariant.api.EntityTag;
import com.invariant.api.Pagination;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.JsonNode;

@Service
public class ProjectService {
    private static final List<String> MANAGED_FIELDS = List.of();
    private static final String SELECT = """
            SELECT p.*,
                (SELECT count(*) FROM invariant.test_cases f WHERE f.project_id = p.id
                    AND f.retired_at IS NULL) AS fixture_count,
                (SELECT verdict FROM invariant.runs r WHERE r.project_id = p.id AND r.mode = 'REPLAY'
                    AND r.verdict IS NOT NULL ORDER BY r.created_at DESC, r.id DESC LIMIT 1) AS latest_verdict,
                (SELECT id FROM invariant.baseline_revisions b WHERE b.project_id = p.id AND b.state = 'APPROVED'
                    ORDER BY b.approved_at DESC, b.id DESC LIMIT 1) AS baseline_id
            FROM invariant.projects p
            """;

    private final JdbcClient jdbc;
    private final Pagination pagination;
    private final WorkspaceLimits workspaceLimits;

    public ProjectService(JdbcClient jdbc, Pagination pagination, WorkspaceLimits workspaceLimits) {
        this.jdbc = jdbc;
        this.pagination = pagination;
        this.workspaceLimits = workspaceLimits;
    }

    public record Settings(int timeoutMs, int concurrency, int responseCapBytes, int retentionDays,
                           boolean mutationsEnabled, boolean latencyGateEnabled, boolean diagnosisEnabled,
                           UUID redactionPolicyRevisionId) {}

    public record View(UUID id, OffsetDateTime createdAt, String name, String description, Settings settings,
                       List<String> managedFields, long fixtureCount, String latestVerdict, UUID currentApprovedBaselineId) {}

    public record Project(View view, long rowVersion) {
        public String etag() {
            // Project summaries can change independently of a configuration edit.
            return "\"" + view.id() + ":" + rowVersion + ":" + view.fixtureCount()
                    + ":" + view.latestVerdict() + ":" + view.currentApprovedBaselineId() + "\"";
        }
    }

    public Project read(UUID id) {
        return jdbc.sql(SELECT + " WHERE p.id = :id").param("id", id)
                .query(ProjectService::row).optional().orElseThrow(ApiError::notFound);
    }

    public void lock(UUID id) {
        // Share the scheduling lock order so edits cannot race pinned plan creation.
        jdbc.sql("SELECT id FROM invariant.projects WHERE id = :id FOR UPDATE").param("id", id)
                .query(UUID.class).optional().orElseThrow(ApiError::notFound);
    }

    public Pagination.Page<View> list(String limitText, String cursor, String session, UUID workspace) {
        int limit = pagination.limit(limitText);
        String scope = "projects:" + session + ":" + workspace;
        var window = pagination.decode(cursor, scope);
        var query = jdbc.sql(SELECT + " WHERE p.workspace_id=:workspace" + Pagination.conditions(window, "p", " AND ") + """
                 ORDER BY p.created_at DESC, p.id DESC LIMIT :limit
                """).param("limit", limit + 1).param("workspace", workspace);
        List<View> rows = Pagination.bind(query, window).query(ProjectService::row).list().stream().map(Project::view).toList();
        return pagination.page(rows, limit, window, scope, view -> new Pagination.Position(view.createdAt(), view.id()));
    }

    @Transactional
    public Project create(JsonNode input, UUID workspace) {
        ApiInput.object(input, "", "name", "description", "settings");
        UUID id = UUID.randomUUID();
        UUID policyId = UUID.randomUUID();
        String name = ApiInput.text(input.path("name"), "/name", true).strip();
        String description = input.has("description") ? ApiInput.text(input.path("description"), "/description", false) : "";
        Settings settings = settings(id, input.path("settings"),
                new Settings(5000, 5, 1048576, 30, false, false, false, policyId), true);

        workspaceLimits.requireProjectCapacity(workspace);
        // V1 defers the policy foreign key so the project and revision can be inserted together.
        bind(jdbc.sql("""
                INSERT INTO invariant.projects
                (id, workspace_id, name, description, timeout_ms, concurrency, response_cap_bytes, retention_days,
                    mutations_enabled, latency_gate_enabled, diagnosis_enabled, redaction_revision_id)
                VALUES (:id, :workspace, :name, :description, :timeout, :concurrency, :cap, :retention, :mutations, :latencyGate, :diagnosis, :policy)
                """).param("workspace", workspace), id, name, description, settings).update();
        jdbc.sql("""
                INSERT INTO invariant.redaction_policy_revisions (project_id, id, revision_no, format_version, rules)
                VALUES (:project, :id, 1, 1, '{}'::jsonb)
                """).param("project", id).param("id", policyId).update();
        return read(id);
    }

    @Transactional
    public Project update(UUID id, String ifMatch, JsonNode input) {
        lock(id);
        Project current = read(id);
        EntityTag.require(ifMatch, current.etag());
        ApiInput.object(input, "", "name", "description", "settings");
        var view = current.view();
        String name = input.has("name") ? ApiInput.text(input.path("name"), "/name", true).strip() : view.name();
        String description = input.has("description")
                ? ApiInput.text(input.path("description"), "/description", false) : view.description();
        Settings settings = settings(id, input.path("settings"), view.settings(), false);
        bind(jdbc.sql("""
                UPDATE invariant.projects SET name = :name, description = :description,
                    timeout_ms = :timeout, concurrency = :concurrency, response_cap_bytes = :cap,
                    retention_days = :retention, mutations_enabled = :mutations,
                    latency_gate_enabled = :latencyGate, diagnosis_enabled = :diagnosis,
                    redaction_revision_id = :policy, row_version = row_version + 1
                WHERE id = :id
                """), id, name, description, settings).update();
        return read(id);
    }

    private Settings settings(UUID projectId, JsonNode node, Settings previous, boolean creating) {
        if (node.isMissingNode()) {
            return previous;
        }
        ApiInput.object(node, "/settings", "timeoutMs", "concurrency", "responseCapBytes", "retentionDays",
                "mutationsEnabled", "latencyGateEnabled", "diagnosisEnabled", "redactionPolicyRevisionId");
        UUID policy = previous.redactionPolicyRevisionId();
        if (node.has("redactionPolicyRevisionId")) {
            String path = "/settings/redactionPolicyRevisionId";
            try {
                policy = ApiInput.id(ApiInput.text(node.path("redactionPolicyRevisionId"), path, true));
            } catch (ApiError error) {
                throw ApiError.invalid(path, "INVALID_POLICY_REFERENCE");
            }
            if (creating || jdbc.sql("""
                    SELECT id FROM invariant.redaction_policy_revisions WHERE project_id = :project AND id = :id
                    """).param("project", projectId).param("id", policy).query(UUID.class).optional().isEmpty()) {
                throw ApiError.invalid(path, "INVALID_POLICY_REFERENCE");
            }
        }
        return new Settings(number(node, "timeoutMs", previous.timeoutMs(), Integer.MAX_VALUE),
                number(node, "concurrency", previous.concurrency(), 10),
                number(node, "responseCapBytes", previous.responseCapBytes(), 1048576),
                number(node, "retentionDays", previous.retentionDays(), Integer.MAX_VALUE),
                flag(node, "mutationsEnabled", previous.mutationsEnabled()),
                flag(node, "latencyGateEnabled", previous.latencyGateEnabled()),
                flag(node, "diagnosisEnabled", previous.diagnosisEnabled()), policy);
    }

    private static boolean flag(JsonNode node, String field, boolean fallback) {
        return node.has(field) ? ApiInput.flag(node.path(field), "/settings/" + field) : fallback;
    }

    private static int number(JsonNode node, String field, int fallback, int max) {
        return node.has(field) ? ApiInput.number(node.path(field), "/settings/" + field, max) : fallback;
    }

    private static JdbcClient.StatementSpec bind(JdbcClient.StatementSpec sql, UUID id, String name,
                                                 String description, Settings settings) {
        return sql.param("id", id).param("name", name).param("description", description)
                .param("timeout", settings.timeoutMs()).param("concurrency", settings.concurrency())
                .param("cap", settings.responseCapBytes()).param("retention", settings.retentionDays())
                .param("mutations", settings.mutationsEnabled()).param("latencyGate", settings.latencyGateEnabled())
                .param("diagnosis", settings.diagnosisEnabled()).param("policy", settings.redactionPolicyRevisionId());
    }

    private static Project row(ResultSet row, int index) throws SQLException {
        var settings = new Settings(row.getInt("timeout_ms"), row.getInt("concurrency"), row.getInt("response_cap_bytes"),
                row.getInt("retention_days"), row.getBoolean("mutations_enabled"), row.getBoolean("latency_gate_enabled"),
                row.getBoolean("diagnosis_enabled"), row.getObject("redaction_revision_id", UUID.class));
        return new Project(new View(row.getObject("id", UUID.class), row.getObject("created_at", OffsetDateTime.class),
                row.getString("name"), row.getString("description"), settings, MANAGED_FIELDS, row.getLong("fixture_count"),
                row.getString("latest_verdict"), row.getObject("baseline_id", UUID.class)), row.getLong("row_version"));
    }
}
