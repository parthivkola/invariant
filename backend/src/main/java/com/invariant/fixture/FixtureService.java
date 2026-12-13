package com.invariant.fixture;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.invariant.api.ApiError;
import com.invariant.api.EntityTag;
import com.invariant.api.Pagination;
import com.invariant.project.ProjectService;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@Service
class FixtureService {
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

    private static final String CURRENT = """
            SELECT t.id AS fixture_id, t.project_id, t.created_at AS fixture_created_at, t.retired_at, t.row_version, v.*,
                checks.valid,
                ARRAY(
                    SELECT b.id FROM invariant.baseline_revisions b
                    JOIN invariant.runs r ON r.project_id = b.project_id AND r.baseline_id = b.id AND r.mode = 'CAPTURE'
                    JOIN invariant.run_cases c ON c.project_id = r.project_id AND c.run_id = r.id
                    WHERE b.project_id = t.project_id AND b.state = 'APPROVED' AND c.fixture_revision_id = v.id
                    ORDER BY b.approved_at DESC, b.id DESC
                ) AS baseline_ids
            FROM invariant.test_cases t
            JOIN invariant.projects p ON p.id = t.project_id
            JOIN invariant.redaction_policy_revisions policy
                ON policy.project_id = p.id AND policy.id = p.redaction_revision_id
            JOIN LATERAL (
                SELECT * FROM invariant.test_case_revisions
                WHERE project_id = t.project_id AND test_case_id = t.id
                ORDER BY revision_no DESC LIMIT 1
            ) v ON true
            CROSS JOIN LATERAL (
                SELECT (p.mutations_enabled OR v.method IN ('GET','HEAD','OPTIONS'))
                    AND NOT EXISTS (
                        SELECT 1 FROM jsonb_array_elements_text(policy.rules->'removeHeaders') removed(name)
                        WHERE jsonb_exists(v.comparison_policy->'comparedHeaders', lower(removed.name))
                    ) AS valid
            ) checks
            """;

    private final JdbcClient jdbc;
    private final ProjectService projects;
    private final Pagination pagination;
    private final FixtureValidator validator;

    FixtureService(JdbcClient jdbc, ProjectService projects, Pagination pagination, FixtureValidator validator) {
        this.jdbc = jdbc;
        this.projects = projects;
        this.pagination = pagination;
        this.validator = validator;
    }

    record Revision(UUID id, UUID testCaseId, int version, OffsetDateTime createdAt, String name, JsonNode request,
                    @JsonInclude(JsonInclude.Include.NON_NULL)
                    JsonNode schema, JsonNode policy, UUID comparisonPolicyRevisionId, boolean mandatory) {}
    record View(UUID id, UUID projectId, OffsetDateTime createdAt, String status, String validation,
                Revision currentRevision, List<UUID> approvedBaselineIds) {}
    record Fixture(View view, long rowVersion) {
        String etag() {
            // Coverage and project configuration can change the view without editing the fixture.
            byte[] stamp = digest(JSON.writeValueAsBytes(List.of(view.validation(), view.approvedBaselineIds())));
            return "\"" + view.id() + ":" + rowVersion + ":" + HexFormat.of().formatHex(stamp) + "\"";
        }
    }
    record WriteResult(View view, String etag, int status) {}
    record Validation(JsonNode normalized, List<ApiError.Detail> issues) {}
    record Filters(String q, String method, String validation, String status) {
        Filters {
            if (q != null && (q.isBlank() || q.indexOf(0) >= 0 || q.length() > 65536)) {
                throw badFilter();
            }
            if ((method != null && !Set.of("GET", "HEAD", "OPTIONS", "POST", "PUT", "PATCH", "DELETE").contains(method))
                    || (validation != null && !Set.of("VALID", "INVALID").contains(validation))
                    || (status != null && !Set.of("ACTIVE", "RETIRED").contains(status))) {
                throw badFilter();
            }
        }
        private static ApiError badFilter() {
            return new ApiError(400, "MALFORMED_REQUEST", "One or more fixture filters are invalid.");
        }
    }

    Fixture read(UUID id) {
        return jdbc.sql(CURRENT + " WHERE t.id = :id").param("id", id)
                .query(FixtureService::fixture).optional().orElseThrow(ApiError::notFound);
    }

    Pagination.Page<View> list(UUID project, String limitText, String cursor, String session, Filters filters) {
        projects.read(project);
        int limit = pagination.limit(limitText);
        String scope = "fixtures:" + project + ":" + session + ":" + JSON.writeValueAsString(filters);
        var window = pagination.decode(cursor, scope);
        var query = jdbc.sql(CURRENT + """
                 WHERE t.project_id = :project
                 AND (CAST(:search AS text) IS NULL OR strpos(lower(v.name), lower(:search)) > 0
                      OR strpos(lower(v.path), lower(:search)) > 0)
                 AND (CAST(:method AS text) IS NULL OR v.method = :method)
                 AND (CAST(:valid AS boolean) IS NULL OR checks.valid = :valid)
                 AND (CAST(:retired AS boolean) IS NULL OR (t.retired_at IS NOT NULL) = :retired)
                """ + Pagination.conditions(window, "t", " AND ") + " ORDER BY t.created_at DESC, t.id DESC LIMIT :limit")
                .param("project", project).param("search", filters.q()).param("method", filters.method())
                .param("valid", filters.validation() == null ? null : filters.validation().equals("VALID"))
                .param("retired", filters.status() == null ? null : filters.status().equals("RETIRED"))
                .param("limit", limit + 1);
        var rows = Pagination.bind(query, window).query(FixtureService::fixture).list().stream().map(Fixture::view).toList();
        return pagination.page(rows, limit, window, scope, view -> new Pagination.Position(view.createdAt(), view.id()));
    }

    Pagination.Page<Revision> revisions(UUID fixture, String limitText, String cursor, String session) {
        UUID project = projectOf(fixture);
        int limit = pagination.limit(limitText);
        String scope = "fixture-revisions:" + fixture + ":" + session;
        var window = pagination.decode(cursor, scope);
        var query = jdbc.sql("""
                SELECT r.* FROM invariant.test_case_revisions r WHERE r.project_id = :project AND r.test_case_id = :fixture
                """ + Pagination.conditions(window, "r", " AND ") + " ORDER BY r.created_at DESC, r.id DESC LIMIT :limit")
                .param("project", project).param("fixture", fixture).param("limit", limit + 1);
        var rows = Pagination.bind(query, window).query(FixtureService::revision).list();
        return pagination.page(rows, limit, window, scope, rev -> new Pagination.Position(rev.createdAt(), rev.id()));
    }

    Revision revision(UUID fixture, UUID revision) {
        return jdbc.sql("""
                SELECT r.* FROM invariant.test_case_revisions r
                JOIN invariant.test_cases t ON t.id = r.test_case_id AND t.project_id = r.project_id
                WHERE t.id = :fixture AND r.id = :revision
                """).param("fixture", fixture).param("revision", revision)
                .query(FixtureService::revision).optional().orElseThrow(ApiError::notFound);
    }

    Validation validate(UUID project, JsonNode input) {
        var settings = projects.read(project).view().settings();
        try {
            JsonNode normalized = validator.normalize(input);
            validateForProject(project, normalized, settings);
            return new Validation(normalized, List.of());
        } catch (ApiError error) {
            if (error.details().isEmpty()) {
                throw error;
            }
            return new Validation(null, error.details());
        }
    }

    @Transactional
    public WriteResult create(UUID project, String principal, String key, JsonNode input) {
        return write(project, null, principal, key, null, input);
    }

    @Transactional
    public WriteResult append(UUID fixture, String principal, String key, String ifMatch, JsonNode input) {
        return write(projectOf(fixture), fixture, principal, key, ifMatch, input);
    }

    private WriteResult write(UUID project, UUID fixture, String principal, String key, String ifMatch, JsonNode input) {
        requireKey(key);
        projects.lock(project);
        boolean creating = fixture == null;
        String scope = creating ? "POST /projects/" + project + "/test-cases" : "POST /test-cases/" + fixture + "/revisions";
        ObjectNode normalized = validator.normalize(input);
        byte[] requestDigest = digest(JSON.writeValueAsBytes(normalized));

        // Under the project lock, an accepted retry wins over stale ETags, retirement and changed project settings.
        var receipt = receiptQuery("""
                SELECT request_digest, http_status, response_etag, response_identifiers->>'fixtureId' AS fixture_id,
                       response_identifiers->>'revisionId' AS revision_id
                FROM invariant.api_idempotency_receipts
                WHERE project_id = :project AND principal_kind = 'MEMBER' AND principal_key = :principal
                  AND operation_scope = :scope AND idempotency_key = :key
                """, project, principal, scope, key).query((row, index) -> {
                    if (!MessageDigest.isEqual(requestDigest, row.getBytes("request_digest"))) {
                        throw new ApiError(409, "IDEMPOTENCY_CONFLICT", "This key already identifies a different fixture request.");
                    }
                    return new Receipt(UUID.fromString(row.getString("fixture_id")),
                            UUID.fromString(row.getString("revision_id")), row.getString("response_etag"),
                            row.getInt("http_status"));
                }).optional();
        if (receipt.isPresent()) {
            return replay(receipt.get());
        }

        int nextVersion = 1;
        UUID fixtureId = creating ? UUID.randomUUID() : fixture;
        if (!creating) {
            Fixture previous = read(fixtureId);
            EntityTag.require(ifMatch, previous.etag());
            if (previous.view().status().equals("RETIRED")) {
                throw new ApiError(409, "FIXTURE_RETIRED", "A retired fixture cannot be edited.");
            }
            nextVersion = previous.view().currentRevision().version() + 1;
        }
        validateForProject(normalized, validationContext(project, projects.read(project).view().settings()));
        String nameKey = FixtureValidator.nameKey(normalized.path("name").asString());
        if (jdbc.sql("""
                SELECT id FROM invariant.test_cases WHERE project_id = :project AND name_key = :name AND id <> :id
                """).param("project", project).param("name", nameKey).param("id", fixtureId)
                .query(UUID.class).optional().isPresent()) {
            throw new ApiError(409, "FIXTURE_NAME_CONFLICT", "That name already exists in this project.");
        }

        UUID revisionId;
        if (creating) {
            revisionId = insertFixture(project, fixtureId, normalized);
        } else {
            jdbc.sql("""
                    UPDATE invariant.test_cases SET name_key = :name, row_version = row_version + 1
                    WHERE project_id = :project AND id = :id
                    """).param("project", project).param("id", fixtureId).param("name", nameKey).update();
            revisionId = UUID.randomUUID();
            insertRevision(project, fixtureId, revisionId, nextVersion, normalized);
        }
        Fixture result = read(fixtureId);
        receiptQuery("""
                INSERT INTO invariant.api_idempotency_receipts
                    (project_id, principal_kind, principal_key, operation_scope, idempotency_key, request_digest,
                     http_status, response_identifiers, response_etag)
                VALUES (:project, 'MEMBER', :principal, :scope, :key, :digest, 201,
                        jsonb_build_object('fixtureId', CAST(:fixture AS text), 'revisionId', CAST(:revision AS text)), :tag)
                """, project, principal, scope, key).param("digest", requestDigest).param("fixture", fixtureId)
                .param("revision", revisionId).param("tag", result.etag()).update();
        return new WriteResult(result.view(), result.etag(), 201);
    }

    private record Receipt(UUID fixtureId, UUID revisionId, String etag, int status) {}

    private WriteResult replay(Receipt receipt) {
        View identity = read(receipt.fixtureId()).view();
        Revision original = revision(receipt.fixtureId(), receipt.revisionId());
        // A newly committed revision starts active, valid and without approved baseline coverage.
        View originalResponse = new View(identity.id(), identity.projectId(), identity.createdAt(), "ACTIVE",
                "VALID", original, List.of());
        return new WriteResult(originalResponse, receipt.etag(), receipt.status());
    }

    JdbcClient.StatementSpec receiptQuery(String sql, UUID project, String principal, String scope, String key) {
        return jdbc.sql(sql).param("project", project).param("principal", principal)
                .param("scope", scope).param("key", key);
    }

    @Transactional
    public Fixture retire(UUID fixture, String ifMatch) {
        UUID project = projectOf(fixture);
        projects.lock(project);
        Fixture current = read(fixture);
        EntityTag.require(ifMatch, current.etag());
        if (current.view().status().equals("ACTIVE")) {
            jdbc.sql("""
                    UPDATE invariant.test_cases SET retired_at = clock_timestamp(), row_version = row_version + 1
                    WHERE id = :id AND project_id = :project
                    """).param("id", fixture).param("project", project).update();
        }
        return read(fixture);
    }

    private void validateForProject(UUID project, JsonNode normalized, ProjectService.Settings settings) {
        validateForProject(normalized, validationContext(project, settings));
    }

    record ValidationContext(boolean mutationsEnabled, Set<String> removedHeaders) {}

    ValidationContext validationContext(UUID project, ProjectService.Settings settings) {
        List<String> removed = jdbc.sql("""
                SELECT lower(header.name) FROM invariant.redaction_policy_revisions policy,
                    LATERAL jsonb_array_elements_text(policy.rules->'removeHeaders') AS header(name)
                WHERE policy.project_id = :project AND policy.id = :policy
                """).param("project", project).param("policy", settings.redactionPolicyRevisionId())
                .query(String.class).list();
        return new ValidationContext(settings.mutationsEnabled(), Set.copyOf(removed));
    }

    void validateForProject(JsonNode normalized, ValidationContext context) {
        validator.validateForProject(normalized, context.mutationsEnabled(), context.removedHeaders());
    }

    private UUID projectOf(UUID fixture) {
        return jdbc.sql("SELECT project_id FROM invariant.test_cases WHERE id = :id").param("id", fixture)
                .query(UUID.class).optional().orElseThrow(ApiError::notFound);
    }

    static void requireKey(String key) {
        if (key == null || !key.matches("[A-Za-z0-9._-]{8,128}")) {
            throw ApiError.invalid("/idempotencyKey", "INVALID_IDEMPOTENCY_KEY");
        }
    }

    static byte[] digest(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }

    /** Callers validate the fixture and hold the project write lock. */
    UUID insertFixture(UUID project, UUID fixture, JsonNode normalized) {
        jdbc.sql("INSERT INTO invariant.test_cases (project_id, id, name_key) VALUES (:project, :id, :name)")
                .param("project", project).param("id", fixture)
                .param("name", FixtureValidator.nameKey(normalized.path("name").asString())).update();
        UUID revision = UUID.randomUUID();
        insertRevision(project, fixture, revision, 1, normalized);
        return revision;
    }

    private void insertRevision(UUID project, UUID fixture, UUID revision, int version, JsonNode input) {
        JsonNode request = input.path("request");
        jdbc.sql("""
                INSERT INTO invariant.test_case_revisions
                  (project_id, id, test_case_id, revision_no, name, method, path, query_pairs, headers, request_body,
                   explicit_schema, fixture_format_version, comparison_policy_revision_id, comparison_policy, is_mandatory)
                VALUES (:project, :id, :fixture, :version, :name, :method, :path, CAST(:query AS jsonb),
                        CAST(:headers AS jsonb), CAST(:body AS jsonb), CAST(:schema AS jsonb), :format, :policyId,
                        CAST(:policy AS jsonb), :mandatory)
                """).param("project", project).param("id", revision).param("fixture", fixture).param("version", version)
                .param("name", input.path("name").asString()).param("method", request.path("method").asString())
                .param("path", request.path("path").asString()).param("query", JSON.writeValueAsString(request.path("query")))
                .param("headers", JSON.writeValueAsString(request.path("headers")))
                .param("body", request.has("body") ? JSON.writeValueAsString(request.path("body")) : null)
                .param("schema", input.has("schema") ? JSON.writeValueAsString(input.path("schema")) : null)
                .param("format", com.invariant.fixture.Fixture.FORMAT_VERSION).param("policyId", UUID.randomUUID())
                .param("policy", JSON.writeValueAsString(input.path("policy"))).param("mandatory", input.path("mandatory").asBoolean())
                .update();
    }

    private static Fixture fixture(ResultSet row, int index) throws SQLException {
        List<UUID> baselines = Arrays.stream((Object[]) row.getArray("baseline_ids").getArray())
                .map(Object::toString).map(UUID::fromString).toList();
        return new Fixture(new View(row.getObject("fixture_id", UUID.class), row.getObject("project_id", UUID.class),
                row.getObject("fixture_created_at", OffsetDateTime.class), row.getTimestamp("retired_at") == null ? "ACTIVE" : "RETIRED",
                row.getBoolean("valid") ? "VALID" : "INVALID", revision(row, index), baselines), row.getLong("row_version"));
    }

    private static Revision revision(ResultSet row, int index) throws SQLException {
        ObjectNode request = JSON.createObjectNode().put("method", row.getString("method")).put("path", row.getString("path"));
        request.set("query", JSON.readTree(row.getString("query_pairs")));
        request.set("headers", JSON.readTree(row.getString("headers")));
        // JDBC distinguishes SQL NULL (omitted body) from the JSONB literal null.
        String body = row.getString("request_body");
        if (body != null) {
            request.set("body", JSON.readTree(body));
        }
        String schema = row.getString("explicit_schema");
        return new Revision(row.getObject("id", UUID.class), row.getObject("test_case_id", UUID.class),
                row.getInt("revision_no"), row.getObject("created_at", OffsetDateTime.class), row.getString("name"),
                request, schema == null ? null : JSON.readTree(schema), JSON.readTree(row.getString("comparison_policy")),
                row.getObject("comparison_policy_revision_id", UUID.class), row.getBoolean("is_mandatory"));
    }
}
