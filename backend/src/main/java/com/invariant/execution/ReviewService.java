package com.invariant.execution;

import static com.invariant.execution.ExecutionStore.*;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Set;
import java.util.UUID;

import com.invariant.api.ApiError;
import com.invariant.api.ApiInput;
import com.invariant.api.Pagination;
import com.invariant.project.ProjectService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

@Service
class ReviewService {
    private static final Set<String> DISPOSITIONS = Set.of("REJECT_UNINTENDED_REGRESSION", "ACCEPT_INTENTIONAL_CHANGE",
            "IGNORE_DOCUMENTED_DIFFERENCE", "INVESTIGATE");
    private static final String SELECT = """
            SELECT d.*, r.id AS run_id, r.baseline_id AS affected_baseline, r.redaction_revision_id,
                   c.fixture_revision_id, v.comparison_policy_revision_id
            FROM invariant.review_decisions d
            LEFT JOIN invariant.run_cases c ON (c.project_id,c.id)=(d.project_id,d.run_case_id)
            LEFT JOIN invariant.test_case_revisions v ON (v.project_id,v.id)=(c.project_id,c.fixture_revision_id)
            JOIN invariant.runs r ON r.project_id=d.project_id AND
                (r.id=c.run_id OR (r.baseline_id=d.baseline_id AND r.mode='CAPTURE'))
            """;
    private final ExecutionStore store;
    private final ProjectService projects;
    private final Pagination pagination;

    ReviewService(ExecutionStore store, ProjectService projects, Pagination pagination) {
        this.store = store;
        this.projects = projects;
        this.pagination = pagination;
    }

    record Review(UUID id, OffsetDateTime created, ObjectNode body) {}

    @Transactional
    public JsonNode append(String subject, UUID id, String member, String key, JsonNode input) {
        UUID project = store.projectOf(subject, id);
        projects.lock(project);
        boolean baseline = subject.equals("baseline");
        if (baseline) {
            ApiInput.object(input,"","disposition","rationale");
        } else {
            ApiInput.object(input,"","disposition","rationale","findingId");
        }
        String disposition = ApiInput.text(input.path("disposition"),"/disposition",true);
        if (!DISPOSITIONS.contains(disposition)) {
            throw ApiError.invalid("/disposition","INVALID_REVIEW_DISPOSITION");
        }
        String rationale = ApiInput.text(input.path("rationale"),"/rationale",true).strip();
        UUID finding = input.has("findingId") ? inputId(input,"findingId") : null;
        var normalized = JSON.createObjectNode().put("disposition",disposition).put("rationale",rationale);
        if (finding != null) {
            normalized.put("findingId",finding.toString());
        }
        String operation = "review:" + subject + ":" + id;
        Receipt retry = store.receipt(project,member,operation,key,normalized);
        if (retry != null) {
            return retry.body();
        }
        if (finding != null && !store.jdbc.sql("""
                SELECT EXISTS(SELECT 1 FROM invariant.findings WHERE project_id=:project AND run_case_id=:case AND id=:id)
                """).param("project",project).param("case",id).param("id",finding).query(Boolean.class).single()) {
            throw ApiError.notFound();
        }

        UUID review = UUID.randomUUID();
        store.jdbc.sql("""
                INSERT INTO invariant.review_decisions
                    (project_id,id,baseline_id,run_case_id,finding_id,reviewer_subject,disposition,rationale)
                VALUES (:project,:id,:baseline,:case,:finding,:member,CAST(:disposition AS invariant.review_disposition),:rationale)
                """).param("project",project).param("id",review).param("baseline",baseline ? id : null)
                .param("case",baseline ? null : id).param("finding",finding).param("member",member)
                .param("disposition",disposition).param("rationale",rationale).update();
        ObjectNode result = store.jdbc.sql(SELECT + " WHERE d.project_id=:project AND d.id=:id")
                .param("project",project).param("id",review).query((rs,n) -> view(rs)).single();
        store.save(project,member,operation,key,normalized,201,result,null,null);
        return result;
    }

    Pagination.Page<JsonNode> list(String subject, UUID id, String take, String cursor, String session) {
        UUID project = store.projectOf(subject,id);
        String scope = session + ":reviews:" + subject + ":" + id;
        int limit = pagination.limit(take);
        var window = pagination.decode(cursor,scope);
        String column = subject.equals("baseline") ? "d.baseline_id" : "d.run_case_id";
        var query = store.jdbc.sql(SELECT + " WHERE d.project_id=:project AND " + column + "=:id "
                + Pagination.conditions(window,"d"," AND ") + " ORDER BY d.created_at DESC,d.id DESC LIMIT :limit")
                .param("project",project).param("id",id).param("limit",limit + 1);
        var page = pagination.page(Pagination.bind(query,window)
                .query((rs,n) -> new Review(uuid(rs,"id"),rs.getObject("created_at",OffsetDateTime.class),view(rs)))
                .list(),limit,window,scope,row -> new Pagination.Position(row.created(),row.id()));
        return new Pagination.Page<>(page.items().stream().<JsonNode>map(Review::body).toList(),page.nextCursor());
    }

    private static ObjectNode view(ResultSet rs) throws SQLException {
        var view = JSON.createObjectNode().put("id",rs.getString("id"))
                .put("reviewerId",rs.getString("reviewer_subject")).put("createdAt",time(rs,"created_at"))
                .put("disposition",rs.getString("disposition")).put("rationale",rs.getString("rationale"))
                .put("baselineId",rs.getString("affected_baseline")).put("runId",rs.getString("run_id"))
                .put("redactionPolicyRevisionId",rs.getString("redaction_revision_id"));
        for (String[] pair : new String[][]{{"findingId","finding_id"},{"fixtureRevisionId","fixture_revision_id"},
                {"comparisonPolicyRevisionId","comparison_policy_revision_id"}}) {
            String value = rs.getString(pair[1]);
            if (value != null) {
                view.put(pair[0],value);
            }
        }
        return view;
    }
}
