package com.invariant.fixture;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.invariant.api.ApiError;
import com.invariant.api.ApiInput;
import com.invariant.project.ProjectService;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.SqlArrayValue;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Service
class FixtureImportService {
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();
    private static final byte[] EMPTY_REQUEST_DIGEST = FixtureService.digest(new byte[0]);
    private static final int MAX_ROWS = 100;

    enum Disposition { READY, INVALID, DUPLICATE }

    record Row(int rowIndex, Disposition disposition, @JsonInclude(JsonInclude.Include.NON_NULL) JsonNode normalized,
               List<ApiError.Detail> issues) {}

    record Preview(UUID previewId, OffsetDateTime expiresAt, int parsed, int ready, int invalid,
                   int duplicate, List<Row> rows) {}

    record Commit(List<UUID> fixtureIds, int imported, int skippedInvalid, int skippedDuplicate) {}

    private final JdbcClient jdbc;
    private final FixtureService fixtures;
    private final FixtureValidator validator;
    private final ProjectService projects;

    FixtureImportService(JdbcClient jdbc, FixtureService fixtures, FixtureValidator validator, ProjectService projects) {
        this.jdbc = jdbc;
        this.fixtures = fixtures;
        this.validator = validator;
        this.projects = projects;
    }

    @Transactional
    public Preview preview(UUID project, String principal, JsonNode input) {
        var current = projects.read(project);
        ApiInput.object(input, "", "fixtures");
        var inputRows = input.path("fixtures");
        if (!inputRows.isArray() || inputRows.isEmpty() || inputRows.size() > MAX_ROWS) {
            throw ApiError.invalid("/fixtures", "IMPORT_ROW_COUNT_OUT_OF_RANGE");
        }
        var context = fixtures.validationContext(project, current.view().settings());
        var rows = new ArrayList<Row>();
        for (int index = 0; index < inputRows.size(); index++) {
            try {
                JsonNode normalized = validator.normalize(inputRows.get(index));
                fixtures.validateForProject(normalized, context);
                rows.add(new Row(index, Disposition.READY, normalized, List.of()));
            } catch (ApiError error) {
                if (error.details().isEmpty()) {
                    throw error;
                }
                rows.add(new Row(index, Disposition.INVALID, null, error.details()));
            }
        }

        // Check existing names in one query, then reserve the first valid occurrence in input order.
        Set<String> seen = reservedNames(project, rows);
        for (int index = 0; index < rows.size(); index++) {
            Row row = rows.get(index);
            if (row.disposition() == Disposition.READY && !seen.add(nameKey(row.normalized()))) {
                rows.set(index, new Row(index, Disposition.DUPLICATE, row.normalized(),
                        List.of(new ApiError.Detail("/name", "FIXTURE_NAME_CONFLICT"))));
            }
        }

        UUID id = UUID.randomUUID();
        OffsetDateTime expires = jdbc.sql("""
                INSERT INTO invariant.import_previews
                    (project_id, id, owner_subject, project_version, expires_at, normalized_rows)
                VALUES (:project, :id, :owner, :version, clock_timestamp() + interval '15 minutes', CAST(:rows AS jsonb))
                RETURNING expires_at
                """).param("project", project).param("id", id).param("owner", principal)
                .param("version", current.rowVersion()).param("rows", JSON.writeValueAsString(rows))
                .query(OffsetDateTime.class).single();
        return new Preview(id, expires, rows.size(), count(rows, Disposition.READY), count(rows, Disposition.INVALID),
                count(rows, Disposition.DUPLICATE), List.copyOf(rows));
    }

    @Transactional
    public Commit commit(UUID project, UUID previewId, String principal, String key) {
        FixtureService.requireKey(key);
        projects.lock(project);
        String scope = "POST /projects/" + project + "/test-cases/imports/" + previewId + "/commit";

        // A receipt can outlive the preview. Exact retries must recover it even after consumption or expiry.
        var receipt = fixtures.receiptQuery("""
                SELECT response_identifiers FROM invariant.api_idempotency_receipts
                WHERE project_id = :project AND principal_kind = 'MEMBER' AND principal_key = :principal
                  AND operation_scope = :scope AND idempotency_key = :key
                """, project, principal, scope, key).query(String.class).optional();
        if (receipt.isPresent()) {
            return JSON.readValue(receipt.get(), Commit.class);
        }

        var row = jdbc.sql("""
                SELECT normalized_rows, consumed_at IS NULL AND expires_at > clock_timestamp() AS usable
                FROM invariant.import_previews WHERE project_id = :project AND id = :id AND owner_subject = :owner
                """).param("project", project).param("id", previewId).param("owner", principal)
                .query((rs, index) -> new StoredPreview(rs.getString("normalized_rows"), rs.getBoolean("usable")))
                .optional().orElseThrow(ApiError::notFound);
        if (!row.usable()) {
            throw stale();
        }

        List<Row> rows = JSON.readerForListOf(Row.class).readValue(row.rows());
        List<Row> ready = rows.stream().filter(item -> item.disposition() == Disposition.READY).toList();
        if (ready.isEmpty()) {
            throw ApiError.invalid("/fixtures", "NO_READY_FIXTURES");
        }
        var context = fixtures.validationContext(project, projects.read(project).view().settings());
        Set<String> seen = reservedNames(project, ready);
        List<JsonNode> validated = new ArrayList<>();
        for (Row item : ready) {
            JsonNode normalized;
            try {
                normalized = validator.normalize(item.normalized());
                fixtures.validateForProject(normalized, context);
            } catch (ApiError invalid) {
                throw stale();
            }
            if (!seen.add(nameKey(normalized))) {
                throw stale();
            }
            validated.add(normalized);
        }

        // Recheck the deadline after validation. Consumption, inserts and receipt are one transaction.
        int claimed = jdbc.sql("""
                UPDATE invariant.import_previews SET consumed_at = valid.at
                FROM (SELECT clock_timestamp() AS at) valid
                WHERE project_id = :project AND id = :id AND owner_subject = :owner
                  AND consumed_at IS NULL AND expires_at > valid.at
                """).param("project", project).param("id", previewId).param("owner", principal).update();
        if (claimed == 0) {
            throw stale();
        }
        List<UUID> ids = new ArrayList<>();
        for (JsonNode normalized : validated) {
            UUID fixture = UUID.randomUUID();
            fixtures.insertFixture(project, fixture, normalized);
            ids.add(fixture);
        }

        Commit result = new Commit(ids, ids.size(), count(rows, Disposition.INVALID), count(rows, Disposition.DUPLICATE));
        fixtures.receiptQuery("""
                INSERT INTO invariant.api_idempotency_receipts
                    (project_id, principal_kind, principal_key, operation_scope, idempotency_key, request_digest,
                     http_status, response_identifiers)
                VALUES (:project, 'MEMBER', :principal, :scope, :key, :digest, 201, CAST(:result AS jsonb))
                """, project, principal, scope, key).param("digest", EMPTY_REQUEST_DIGEST)
                .param("result", JSON.writeValueAsString(result)).update();
        return result;
    }

    private record StoredPreview(String rows, boolean usable) {}

    private Set<String> reservedNames(UUID project, List<Row> rows) {
        String[] keys = rows.stream().filter(row -> row.disposition() == Disposition.READY)
                .map(row -> nameKey(row.normalized())).distinct().toArray(String[]::new);
        return new HashSet<>(jdbc.sql("""
                SELECT name_key FROM invariant.test_cases WHERE project_id = :project AND name_key = ANY(:keys)
                """).param("project", project).param("keys", new SqlArrayValue("text", (Object[]) keys))
                .query(String.class).list());
    }

    private static String nameKey(JsonNode fixture) {
        return FixtureValidator.nameKey(fixture.path("name").asString());
    }

    private static int count(List<Row> rows, Disposition disposition) {
        return (int) rows.stream().filter(row -> row.disposition() == disposition).count();
    }

    private static ApiError stale() {
        return new ApiError(409, "IMPORT_PREVIEW_STALE", "This preview can no longer be committed. Preview the file again.");
    }
}
