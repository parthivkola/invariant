package com.invariant.execution;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.UUID;

import com.invariant.api.ApiError;
import com.invariant.api.ApiInput;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@Component
class ExecutionStore {
    static final JsonMapper JSON = new JsonMapper();
    final JdbcClient jdbc;

    ExecutionStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    record Receipt(JsonNode body, String etag) {}
    record Write(JsonNode body, String etag) {}

    UUID projectOf(String subject, UUID id) {
        String sql = switch (subject) {
            case "baseline" -> "SELECT project_id FROM invariant.baseline_revisions WHERE id=:id";
            case "run" -> "SELECT project_id FROM invariant.runs WHERE id=:id";
            case "result" -> "SELECT project_id FROM invariant.run_cases WHERE id=:id";
            default -> throw new IllegalArgumentException();
        };
        return jdbc.sql(sql).param("id", id).query(UUID.class).optional().orElseThrow(ApiError::notFound);
    }

    Receipt receipt(UUID project, String member, String operation, String key, JsonNode request) {
        return receipt(project, member, "MEMBER", operation, key, request);
    }

    Receipt receipt(UUID project, String member, String kind, String operation, String key, JsonNode request) {
        checkKey(key);
        return scope("""
                SELECT request_digest, response_identifiers, response_etag
                FROM invariant.api_idempotency_receipts
                WHERE project_id=:project AND principal_kind=CAST(:kind AS invariant.actor_kind) AND principal_key=:member
                  AND operation_scope=:operation AND idempotency_key=:key
                """, project, member, operation, key).param("kind",kind).query((rs, index) -> {
            if (!MessageDigest.isEqual(rs.getBytes("request_digest"), digest(JSON.writeValueAsString(request)))) {
                throw conflict("IDEMPOTENCY_CONFLICT", "That key was used with a different request.");
            }
            return new Receipt(json(rs, "response_identifiers"), rs.getString("response_etag"));
        }).optional().orElse(null);
    }

    void save(UUID project, String member, String operation, String key, JsonNode request,
              int status, JsonNode response, String etag, UUID run) {
        save(project, member, "MEMBER", operation, key, request, status, response, etag, run);
    }

    void save(UUID project, String member, String kind, String operation, String key, JsonNode request,
              int status, JsonNode response, String etag, UUID run) {
        scope("""
                INSERT INTO invariant.api_idempotency_receipts
                  (project_id, principal_kind, principal_key, operation_scope, idempotency_key, request_digest,
                   http_status, response_identifiers, response_etag, run_id)
                VALUES (:project,CAST(:kind AS invariant.actor_kind),:member,:operation,:key,:digest,:status,CAST(:response AS jsonb),:etag,:run)
                """, project, member, operation, key)
                .param("kind",kind).param("digest", digest(JSON.writeValueAsString(request))).param("status", status)
                .param("response", JSON.writeValueAsString(response)).param("etag", etag).param("run", run).update();
    }

    private JdbcClient.StatementSpec scope(String sql, UUID project, String member, String operation, String key) {
        return jdbc.sql(sql).param("project", project).param("member", member).param("operation", operation)
                .param("key", key);
    }

    static void checkKey(String key) {
        if (key == null || !key.matches("[A-Za-z0-9._-]{8,128}")) {
            throw ApiError.invalid("/headers/Idempotency-Key", "IDEMPOTENCY_KEY_REQUIRED");
        }
    }

    static byte[] digest(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    static ApiError conflict(String code, String message) {
        return new ApiError(409, code, message);
    }

    static JsonNode json(ResultSet row, String column) throws SQLException {
        String value = row.getString(column);
        return value == null ? null : JSON.readTree(value);
    }

    static String time(ResultSet row, String column) throws SQLException {
        OffsetDateTime value = row.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant().toString();
    }

    static UUID uuid(ResultSet row, String column) throws SQLException {
        return row.getObject(column, UUID.class);
    }

    static UUID inputId(JsonNode node, String field) {
        String value = ApiInput.text(node.path(field), "/" + field, true);
        return ApiInput.id(value);
    }

    static ObjectNode testbed(JsonNode value) {
        ApiInput.object(value, "/testbed", "seedVersion", "dependencyVersion", "settingsVersion", "concurrency",
                "isolationConfirmed", "resetConfirmed");
        ObjectNode safe = JSON.createObjectNode();
        for (String field : new String[]{"seedVersion", "dependencyVersion", "settingsVersion"}) {
            if (value.has(field)) {
                String version = ApiInput.text(value.path(field), "/testbed/" + field, true);
                if (!version.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")) {
                    throw ApiError.invalid("/testbed/" + field, "SAFE_VERSION_ID_REQUIRED");
                }
                safe.put(field, version);
            }
        }
        if (value.has("concurrency")) {
            safe.put("concurrency", ApiInput.number(value.path("concurrency"), "/testbed/concurrency", 10));
        }
        for (String field : new String[]{"isolationConfirmed", "resetConfirmed"}) {
            if (value.has(field)) {
                safe.put(field, ApiInput.flag(value.path(field), "/testbed/" + field));
            }
        }
        return safe;
    }

    static boolean comparable(JsonNode declared, JsonNode observed, boolean mutation) {
        for (String field : new String[]{"seedVersion", "dependencyVersion", "settingsVersion", "concurrency"}) {
            if (!declared.has(field) || !declared.path(field).equals(observed.path(field))) {
                return false;
            }
        }
        return !mutation || isolated(declared) && isolated(observed);
    }

    static boolean isolated(JsonNode value) {
        return value.path("resetConfirmed").asBoolean(false) && value.path("isolationConfirmed").asBoolean(false);
    }
}
