package com.invariant.execution;

import static com.invariant.execution.ExecutionStore.*;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import com.invariant.api.ApiError;
import com.invariant.api.ApiInput;
import com.invariant.project.ProjectService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;

@Service
class DiagnosticEvidence {
    // Clients extract these categories from local logs or diffs. Arbitrary text never enters this path.
    private static final Set<String> CAUSES = Set.of("SERIALIZATION_CHANGED", "FIELD_REMOVED", "TYPE_CHANGED",
            "HANDLER_EXCEPTION", "DEPENDENCY_ERROR", "AUTH_CONFIGURATION_CHANGED", "ROUTE_CHANGED",
            "CONTROLLED_DELAY", "VALUE_MAPPING_CHANGED", "MEDIA_TYPE_CHANGED");
    private static final Set<String> EVENT_CODES = Set.of("ENCODER_OMITS_NULLS","ENCODER_NAMING_STRATEGY_CHANGED",
            "REQUIRED_PROPERTY_REMOVED_FROM_RESPONSE","RESPONSE_FIELD_DELETED","PARSER_EXPECTED_NUMBER_GOT_TEXT",
            "RESPONSE_PROPERTY_CONVERTED_TO_ARRAY","UNHANDLED_EXCEPTION_IN_REQUEST_HANDLER","HANDLER_THREW_BEFORE_RESPONSE",
            "DOWNSTREAM_CONNECTION_REFUSED","DATABASE_POOL_UNAVAILABLE","TOKEN_AUDIENCE_CONFIGURATION_CHANGED",
            "AUTH_SCOPE_POLICY_REJECTED_REQUEST","ROUTE_PREFIX_CHANGED","NO_MATCHING_HANDLER_ROUTE",
            "MOCK_RESPONSE_DELAY_ADDED","TEST_DELAY_HOOK_ACTIVATED","ENUM_MAPPING_TABLE_CHANGED",
            "BOOLEAN_MAPPING_REVERSED","RESPONSE_NOW_USES_TEXT_MEDIA_TYPE","RESPONSE_CONTENT_TYPE_SWITCHED_TO_XML");
    private final ExecutionStore store;
    private final ProjectService projects;

    DiagnosticEvidence(ExecutionStore store, ProjectService projects) {
        this.store = store;
        this.projects = projects;
    }

    @Transactional
    public JsonNode upload(UUID project, String actor, String kind, String key, JsonNode input) {
        ApiInput.object(input,"","commitSha","fixtureId","source","excerpt");
        UUID fixture = inputId(input,"fixtureId");
        String commit = ApiInput.text(input.path("commitSha"),"/commitSha",true).toLowerCase(Locale.ROOT);
        if (!commit.matches("[0-9a-f]{40}([0-9a-f]{24})?")) {
            throw ApiError.invalid("/commitSha","FULL_GIT_SHA_REQUIRED");
        }
        String source = ApiInput.text(input.path("source"),"/source",true);
        if (!Set.of("LOG","DIFF").contains(source)) {
            throw ApiError.invalid("/source","INVALID_EVIDENCE_SOURCE");
        }
        String excerpt = ApiInput.text(input.path("excerpt"),"/excerpt",true);
        if (!(CAUSES.contains(excerpt) || EVENT_CODES.contains(excerpt))) {
            throw ApiError.invalid("/excerpt","SANITIZED_EVENT_CODE_REQUIRED");
        }
        var request = JSON.createObjectNode().put("fixtureId",fixture.toString()).put("commitSha",commit)
                .put("source",source).put("excerpt",excerpt);
        projects.lock(project);
        Receipt existing = store.receipt(project,actor,kind,"upload-evidence",key,request);
        if (existing != null) {
            return existing.body();
        }
        UUID id = UUID.randomUUID();
        int changed = store.jdbc.sql("""
                INSERT INTO invariant.run_evidence_uploads
                  (project_id,id,test_case_id,commit_sha,owner_kind,owner_key,source,expires_at,sanitized_excerpt)
                SELECT project_id,:id,id,:commit,CAST(:kind AS invariant.actor_kind),:actor,:source,
                       clock_timestamp()+interval '1 day',:excerpt
                FROM invariant.test_cases WHERE project_id=:project AND id=:fixture
                """).param("project",project).param("id",id).param("fixture",fixture).param("commit",commit)
                .param("kind",kind).param("actor",actor).param("source",source).param("excerpt",excerpt).update();
        if (changed != 1) {
            throw ApiError.notFound();
        }
        var response = JSON.createObjectNode().put("evidenceId",id.toString());
        store.save(project,actor,kind,"upload-evidence",key,request,201,response,null,null);
        return response;
    }

    static boolean knownCause(String code) {
        return CAUSES.contains(code);
    }

    static List<UUID> refs(JsonNode input) {
        if (input.isMissingNode()) {
            return List.of();
        }
        var ids = ApiInput.strings(input,"/evidenceRefs");
        if (ids.size() > 20) {
            throw ApiError.invalid("/evidenceRefs","TOO_MANY_EVIDENCE_REFS");
        }
        return ids.stream().map(ApiInput::id).distinct().sorted().toList();
    }

    void attach(UUID project, UUID run, String commit, String actor, String kind, List<UUID> ids) {
        for (UUID id : ids) {
            int attached = store.jdbc.sql("""
                    INSERT INTO invariant.run_evidence_links (project_id,run_id,evidence_id,commit_sha)
                    SELECT u.project_id,:run,u.id,u.commit_sha
                    FROM invariant.run_evidence_uploads u JOIN invariant.run_cases c
                      ON (c.project_id,c.test_case_id)=(u.project_id,u.test_case_id)
                    WHERE u.project_id=:project AND u.id=:id AND c.run_id=:run AND u.commit_sha=:commit
                      AND u.owner_kind=CAST(:kind AS invariant.actor_kind) AND u.owner_key=:actor
                      AND u.expires_at>clock_timestamp() AND u.sanitized_excerpt IS NOT NULL
                    """).param("run",run).param("project",project).param("id",id).param("commit",commit)
                    .param("kind",kind).param("actor",actor).update();
            if (attached != 1) {
                throw ApiError.notFound();
            }
        }
        if (!ids.isEmpty()) {
            store.jdbc.sql("""
                    INSERT INTO invariant.evidence_items (project_id,id,run_id,run_case_id,source,upload_id)
                    SELECT u.project_id,gen_random_uuid(),c.run_id,c.id,u.source,u.id
                    FROM invariant.run_evidence_links l JOIN invariant.run_evidence_uploads u
                      ON (l.project_id,l.evidence_id)=(u.project_id,u.id)
                    JOIN invariant.run_cases c ON (c.project_id,c.run_id,c.test_case_id)=(l.project_id,l.run_id,u.test_case_id)
                    WHERE l.project_id=:project AND l.run_id=:run
                    """).param("project",project).param("run",run).update();
        }
    }

    void registerFindings(UUID project, UUID result) {
        store.jdbc.sql("""
                INSERT INTO invariant.evidence_items (project_id,id,run_id,run_case_id,source,finding_id,sanitized_excerpt)
                SELECT project_id,id,run_id,run_case_id,'FINDING',id,jsonb_build_object('ruleId',rule_id,'severity',severity)
                FROM invariant.findings WHERE project_id=:project AND run_case_id=:id
                  AND severity='BREAKING' ORDER BY rule_id,id LIMIT 12
                ON CONFLICT DO NOTHING
                """).param("project",project).param("id",result).update();
    }

    private static final String READ = """
            SELECT i.*, CASE WHEN retention.purge_after<=clock_timestamp() OR upload.expires_at<=clock_timestamp()
                                      OR retention.purged_at IS NOT NULL THEN 'EXPIRED'
                             WHEN i.sanitized_excerpt IS NOT NULL OR upload.sanitized_excerpt IS NOT NULL THEN 'AVAILABLE'
                             ELSE 'MISSING' END AS state,
                   COALESCE(i.sanitized_excerpt,jsonb_build_object('eventCode',upload.sanitized_excerpt)) AS content
            FROM invariant.evidence_items i JOIN invariant.run_evidence_retention retention
              ON (i.project_id,i.run_id)=(retention.project_id,retention.run_id)
            LEFT JOIN invariant.run_evidence_uploads upload ON (i.project_id,i.upload_id)=(upload.project_id,upload.id)
            WHERE i.project_id=:project AND i.run_case_id=:result
            """;

    JsonNode read(UUID result, UUID evidence) {
        UUID project = store.projectOf("result",result);
        return store.jdbc.sql(READ + " AND i.id=:evidence")
                .param("project",project).param("result",result).param("evidence",evidence)
                .query((row,n) -> {
                    var view = JSON.createObjectNode().put("id",row.getString("id")).put("resultId",result.toString())
                            .put("source",row.getString("source")).put("state",row.getString("state"));
                    if (view.path("state").asString().equals("AVAILABLE")) {
                        view.set("content",json(row,"content"));
                    }
                    return (JsonNode) view;
                }).optional().orElseThrow(ApiError::notFound);
    }

    ArrayNode providerInput(UUID project, UUID result) {
        var items = JSON.createArrayNode();
        store.jdbc.sql("SELECT * FROM (" + READ + """
                ) evidence WHERE state='AVAILABLE' ORDER BY (source='FINDING'),id LIMIT 12
                """).param("project",project).param("result",result).query((row,n) -> {
                    var item = items.addObject().put("id",row.getString("id")).put("source",row.getString("source"));
                    return item.set("signal",json(row,"content"));
                }).list();
        return items;
    }
}
