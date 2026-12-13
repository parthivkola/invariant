package com.invariant.environment;

import java.net.URI;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import com.invariant.api.ApiError;
import com.invariant.api.ApiInput;
import com.invariant.api.EntityTag;
import com.invariant.api.Pagination;
import com.invariant.project.ProjectService;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.SqlArrayValue;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.JsonNode;

@Service
class EnvironmentService {
    private static final String SELECT = """
            SELECT e.id, e.project_id, e.alias, e.row_version, e.created_at, e.retired_at,
                   r.revision_no, r.role, r.base_url, r.allowed_hosts, r.secret_refs, r.timeout_ms, r.concurrency
            FROM invariant.environments e
            JOIN LATERAL (
                SELECT * FROM invariant.environment_revisions
                WHERE project_id = e.project_id AND environment_id = e.id
                ORDER BY revision_no DESC LIMIT 1
            ) r ON true
            """;

    private final JdbcClient jdbc;
    private final ProjectService projects;
    private final Pagination pagination;

    EnvironmentService(JdbcClient jdbc, ProjectService projects, Pagination pagination) {
        this.jdbc = jdbc;
        this.projects = projects;
        this.pagination = pagination;
    }

    record View(UUID id, UUID projectId, int version, OffsetDateTime createdAt, OffsetDateTime retiredAt,
                String alias, String role, String baseUrl, List<String> allowedHosts, List<String> secretRefs,
                Integer timeoutMs, Integer concurrency) {}

    record Environment(View view, long rowVersion) {
        String etag() {
            return EntityTag.of(view.id(), rowVersion);
        }
    }

    private record Settings(String alias, String role, String baseUrl, List<String> allowedHosts,
                            List<String> secretRefs, Integer timeoutMs, Integer concurrency) {}

    Environment read(UUID id) {
        return jdbc.sql(SELECT + " WHERE e.id = :id").param("id", id)
                .query(EnvironmentService::row).optional().orElseThrow(ApiError::notFound);
    }

    Pagination.Page<View> list(UUID projectId, String limitText, String cursor, String session) {
        projects.read(projectId);
        int limit = pagination.limit(limitText);
        String scope = "environments:" + projectId + ":" + session;
        var window = pagination.decode(cursor, scope);
        var query = jdbc.sql(SELECT + " WHERE e.project_id = :project " + Pagination.conditions(window, "e", " AND ") + """
                 ORDER BY e.created_at DESC, e.id DESC LIMIT :limit
                """).param("project", projectId).param("limit", limit + 1);
        var rows = Pagination.bind(query, window).query(EnvironmentService::row).list().stream().map(Environment::view).toList();
        return pagination.page(rows, limit, window, scope, view -> new Pagination.Position(view.createdAt(), view.id()));
    }

    @Transactional
    public Environment create(UUID projectId, JsonNode input) {
        projects.lock(projectId);
        var project = projects.read(projectId).view().settings();
        var settings = settings(input, null, project);
        UUID id = UUID.randomUUID();
        checkAlias(projectId, id, settings.alias());
        jdbc.sql("INSERT INTO invariant.environments (project_id, id, alias, alias_key) VALUES (:project, :id, :alias, :key)")
                .param("project", projectId).param("id", id).param("alias", settings.alias())
                .param("key", aliasKey(settings.alias())).update();
        append(projectId, id, 1, settings);
        return read(id);
    }

    @Transactional
    public Environment update(UUID id, String ifMatch, JsonNode input) {
        UUID projectId = lockProject(id);
        Environment current = read(id);
        EntityTag.require(ifMatch, current.etag());
        var view = current.view();
        if (view.retiredAt() != null) {
            throw new ApiError(409, "ENVIRONMENT_INELIGIBLE", "A retired environment cannot be edited.");
        }
        var settings = settings(input, view, projects.read(projectId).view().settings());
        checkAlias(projectId, id, settings.alias());
        // The identity and the new immutable snapshot are published in the same transaction.
        jdbc.sql("""
                UPDATE invariant.environments SET alias = :alias, alias_key = :key, row_version = row_version + 1
                WHERE project_id = :project AND id = :id
                """).param("alias", settings.alias()).param("key", aliasKey(settings.alias()))
                .param("project", projectId).param("id", id).update();
        append(projectId, id, view.version() + 1, settings);
        return read(id);
    }

    @Transactional
    public Environment retire(UUID id, String ifMatch) {
        UUID projectId = lockProject(id);
        Environment current = read(id);
        EntityTag.require(ifMatch, current.etag());
        if (current.view().retiredAt() == null) {
            jdbc.sql("""
                    UPDATE invariant.environments SET retired_at = clock_timestamp(), row_version = row_version + 1
                    WHERE project_id = :project AND id = :id
                    """).param("project", projectId).param("id", id).update();
        }
        return read(id);
    }

    private UUID lockProject(UUID id) {
        UUID projectId = jdbc.sql("SELECT project_id FROM invariant.environments WHERE id = :id")
                .param("id", id).query(UUID.class).optional().orElseThrow(ApiError::notFound);
        projects.lock(projectId);
        return projectId;
    }

    private void checkAlias(UUID projectId, UUID environmentId, String alias) {
        if (jdbc.sql("""
                SELECT id FROM invariant.environments WHERE project_id = :project AND alias_key = :key AND id <> :id
                """).param("project", projectId).param("key", aliasKey(alias)).param("id", environmentId)
                .query(UUID.class).optional().isPresent()) {
            throw new ApiError(409, "ENVIRONMENT_ALIAS_CONFLICT", "That alias already exists in this project.");
        }
    }

    private static String aliasKey(String alias) {
        return alias.toLowerCase(Locale.ROOT);
    }

    private void append(UUID projectId, UUID id, int version, Settings settings) {
        jdbc.sql("""
                INSERT INTO invariant.environment_revisions
                    (project_id, environment_id, revision_no, alias_snapshot, role, base_url,
                     allowed_hosts, secret_refs, timeout_ms, concurrency)
                VALUES (:project, :id, :version, :alias, CAST(:role AS invariant.environment_role),
                        :base, :hosts, :secrets, :timeout, :concurrency)
                """).param("project", projectId).param("id", id).param("version", version)
                .param("alias", settings.alias()).param("role", settings.role()).param("base", settings.baseUrl())
                .param("hosts", new SqlArrayValue("text", settings.allowedHosts().toArray()))
                .param("secrets", new SqlArrayValue("text", settings.secretRefs().toArray()))
                .param("timeout", settings.timeoutMs()).param("concurrency", settings.concurrency()).update();
    }

    private static Settings settings(JsonNode input, View previous, ProjectService.Settings project) {
        ApiInput.object(input, "", "alias", "role", "baseUrl", "allowedHosts", "secretRefs", "timeoutMs", "concurrency");
        boolean creating = previous == null;
        String alias = creating || input.has("alias")
                ? ApiInput.text(input.path("alias"), "/alias", true).strip() : previous.alias();
        String role = creating || input.has("role") ? ApiInput.text(input.path("role"), "/role", true) : previous.role();
        if (!role.equals("KNOWN_GOOD") && !role.equals("CANDIDATE")) {
            throw ApiError.invalid("/role", "INVALID_ENVIRONMENT_ROLE");
        }
        List<String> hosts = creating || input.has("allowedHosts")
                ? parseHosts(input.path("allowedHosts")) : previous.allowedHosts();
        List<String> secrets = input.has("secretRefs") ? parseSecrets(input.path("secretRefs"))
                : creating ? List.of() : previous.secretRefs();
        String url = input.has("baseUrl") ? (input.path("baseUrl").isNull() ? null
                : ApiInput.text(input.path("baseUrl"), "/baseUrl", true)) : creating ? null : previous.baseUrl();
        if (url != null) {
            validateUrl(url, hosts);
        }
        return new Settings(alias, role, url, hosts, secrets,
                limit(input, "timeoutMs", project.timeoutMs(), creating ? null : previous.timeoutMs()),
                limit(input, "concurrency", project.concurrency(), creating ? null : previous.concurrency()));
    }

    private static Integer limit(JsonNode input, String key, int projectLimit, Integer previous) {
        if (!input.has(key)) {
            return previous;
        }
        JsonNode value = input.path(key);
        return value.isNull() ? null : ApiInput.number(value, "/" + key, projectLimit);
    }

    private static List<String> parseHosts(JsonNode node) {
        var result = new LinkedHashSet<String>();
        for (String host : ApiInput.strings(node, "/allowedHosts")) {
            try {
                URI uri = URI.create("http://" + host);
                if (uri.getHost() == null || !uri.getHost().equalsIgnoreCase(host)) {
                    throw ApiError.invalid("/allowedHosts", "HOST_REQUIRED");
                }
            } catch (IllegalArgumentException error) {
                throw ApiError.invalid("/allowedHosts", "HOST_REQUIRED");
            }
            if (!result.add(host.toLowerCase(Locale.ROOT))) {
                throw ApiError.invalid("/allowedHosts", "DUPLICATE_HOST");
            }
        }
        if (result.isEmpty()) {
            throw ApiError.invalid("/allowedHosts", "HOST_REQUIRED");
        }
        return List.copyOf(result);
    }

    private static List<String> parseSecrets(JsonNode node) {
        var result = new LinkedHashSet<String>();
        for (String name : ApiInput.strings(node, "/secretRefs")) {
            if (!name.matches("[A-Za-z_][A-Za-z0-9_.-]*")) {
                throw ApiError.invalid("/secretRefs", "SECRET_REFERENCE_NAME_REQUIRED");
            }
            if (!result.add(name)) {
                throw ApiError.invalid("/secretRefs", "DUPLICATE_SECRET_REFERENCE");
            }
        }
        return List.copyOf(result);
    }

    private static void validateUrl(String url, List<String> hosts) {
        URI uri;
        try {
            uri = URI.create(url);
        } catch (IllegalArgumentException error) {
            throw ApiError.invalid("/baseUrl", "INVALID_BASE_URL");
        }
        // Host allowlists are checked syntactically here. DNS and connection checks belong to the client agent.
        if ((!"http".equalsIgnoreCase(uri.getScheme()) && !"https".equalsIgnoreCase(uri.getScheme()))
                || uri.getHost() == null || uri.getRawUserInfo() != null || uri.getRawQuery() != null
                || uri.getRawFragment() != null || uri.getPort() == 0 || uri.getPort() > 65535) {
            throw ApiError.invalid("/baseUrl", "INVALID_BASE_URL");
        }
        if (!hosts.contains(uri.getHost().toLowerCase(Locale.ROOT))) {
            throw ApiError.invalid("/baseUrl", "HOST_NOT_ALLOWLISTED");
        }
    }

    private static Environment row(ResultSet row, int index) throws SQLException {
        return new Environment(new View(row.getObject("id", UUID.class), row.getObject("project_id", UUID.class),
                row.getInt("revision_no"), row.getObject("created_at", OffsetDateTime.class),
                row.getObject("retired_at", OffsetDateTime.class), row.getString("alias"), row.getString("role"),
                row.getString("base_url"), List.of((String[]) row.getArray("allowed_hosts").getArray()),
                List.of((String[]) row.getArray("secret_refs").getArray()),
                row.getObject("timeout_ms", Integer.class), row.getObject("concurrency", Integer.class)),
                row.getLong("row_version"));
    }
}
