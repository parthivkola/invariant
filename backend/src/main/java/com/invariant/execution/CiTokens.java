package com.invariant.execution;

import java.security.SecureRandom;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import com.invariant.api.ApiError;
import com.invariant.api.ApiInput;
import com.invariant.api.Pagination;
import com.invariant.project.ProjectService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import static com.invariant.execution.ExecutionStore.*;

@Service
class CiTokens {
    private static final Set<String> SCOPES = Set.of("runs:submit", "runs:read", "agents:bootstrap");
    private static final String COLUMNS = "id,project_id,name,array_to_string(scopes,',') AS scopes,created_at,expires_at,revoked_at";
    private final SecureRandom random = new SecureRandom();
    private final ExecutionStore store;
    private final ProjectService projects;
    private final Pagination pagination;

    CiTokens(ExecutionStore store, ProjectService projects, Pagination pagination) {
        this.store = store;
        this.projects = projects;
        this.pagination = pagination;
    }

    record Actor(UUID project, UUID id) {}
    private record Token(Actor actor, Set<String> scopes) {}

    Actor authorize(HttpServletRequest request, String scope) {
        String header = request.getHeader("Authorization");
        if (header == null || !header.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return null;
        }
        if (!request.isSecure()) {
            throw new ApiError(403, "HTTPS_REQUIRED", "Use HTTPS for CI operations.");
        }
        String credential = header.substring(7);
        if (!credential.matches("ivci_[A-Za-z0-9_-]{43}")) {
            throw ApiError.invalidCredential();
        }
        var token = store.jdbc.sql("""
                SELECT project_id,ci_identity_id,array_to_string(scopes,',') AS scopes
                FROM invariant.api_tokens WHERE token_digest=:digest
                  AND revoked_at IS NULL AND expires_at > clock_timestamp()
                """).param("digest", digest(credential)).query((rs,n) ->
                new Token(new Actor(uuid(rs,"project_id"), uuid(rs,"ci_identity_id")),
                        Set.of(rs.getString("scopes").split(","))))
                .optional().orElseThrow(ApiError::invalidCredential);
        if (!token.scopes.contains(scope)) {
            throw ApiError.forbidden();
        }
        return token.actor;
    }

    void requireOwned(Actor actor, UUID id, String kind) {
        if (actor == null) return;
        String sql = switch (kind) {
            case "run" -> "SELECT id FROM invariant.runs WHERE project_id=:project AND ci_identity_id=:ci AND id=:id";
            case "result" -> """
                    SELECT c.id FROM invariant.run_cases c JOIN invariant.runs r
                      ON (r.project_id,r.id)=(c.project_id,c.run_id)
                    WHERE r.project_id=:project AND r.ci_identity_id=:ci AND c.id=:id
                    """;
            case "agent" -> """
                    SELECT a.id FROM invariant.execution_agents a JOIN invariant.runs r
                      ON (r.project_id,r.id)=(a.project_id,a.scoped_run_id)
                    WHERE r.project_id=:project AND r.ci_identity_id=:ci AND a.id=:id
                    """;
            default -> throw new IllegalArgumentException();
        };
        store.jdbc.sql(sql).param("project",actor.project).param("ci",actor.id).param("id",id)
                .query(UUID.class).optional().orElseThrow(ApiError::notFound);
    }

    @Transactional
    public JsonNode issue(UUID project, String member, UUID correlation, JsonNode input) {
        projects.lock(project);
        ApiInput.object(input,"","name","scopes","expiresAt","replacesTokenId");
        String name = ApiInput.text(input.path("name"),"/name",true).strip();
        var scopes = ApiInput.strings(input.path("scopes"),"/scopes");
        if (name.isEmpty() || name.length() > 200 || name.indexOf(0) >= 0) throw ApiError.invalid("/name","INVALID_NAME");
        if (scopes.isEmpty() || !SCOPES.containsAll(scopes) || new HashSet<>(scopes).size() != scopes.size()) {
            throw ApiError.invalid("/scopes","INVALID_CI_SCOPES");
        }
        OffsetDateTime expiry;
        try {
            expiry = OffsetDateTime.parse(ApiInput.text(input.path("expiresAt"),"/expiresAt",true));
        } catch (java.time.format.DateTimeParseException invalid) {
            throw ApiError.invalid("/expiresAt","INVALID_EXPIRY");
        }
        if (!expiry.isAfter(store.jdbc.sql("SELECT clock_timestamp()").query(OffsetDateTime.class).single())) {
            throw ApiError.invalid("/expiresAt","INVALID_EXPIRY");
        }
        UUID identity = UUID.randomUUID();
        if (input.has("replacesTokenId")) {
            identity = store.jdbc.sql("SELECT ci_identity_id FROM invariant.api_tokens WHERE project_id=:project AND id=:id")
                    .param("project",project).param("id",inputId(input,"replacesTokenId"))
                    .query(UUID.class).optional().orElseThrow(ApiError::notFound);
        } else {
            store.jdbc.sql("INSERT INTO invariant.ci_identities(project_id,id) VALUES(:project,:id)")
                    .param("project",project).param("id",identity).update();
        }
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String credential = "ivci_" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        UUID id = UUID.randomUUID();
        var view = store.jdbc.sql("""
                INSERT INTO invariant.api_tokens(project_id,id,ci_identity_id,name,token_digest,scopes,expires_at)
                VALUES(:project,:id,:identity,:name,:digest,CAST(string_to_array(:scopes,',') AS invariant.ci_scope[]),:expiry)
                RETURNING """ + " " + COLUMNS)
                .param("project",project).param("id",id).param("identity",identity).param("name",name)
                .param("digest",digest(credential)).param("scopes",String.join(",",scopes)).param("expiry",expiry)
                .query((rs,n) -> view(rs)).single();
        audit(project,member,correlation,id,"CI_TOKEN_ISSUED");
        return JSON.createObjectNode().put("credential",credential).set("token",view);
    }

    Pagination.Page<JsonNode> list(UUID project, String session, String take, String cursor) {
        projects.read(project);
        String scope = "ci-tokens:" + project + ":" + session;
        var window = pagination.decode(cursor,scope);
        int limit = pagination.limit(take);
        var query = store.jdbc.sql("SELECT " + COLUMNS + " FROM invariant.api_tokens t WHERE t.project_id=:project "
                + Pagination.conditions(window,"t","AND ") + "ORDER BY t.created_at DESC,t.id DESC LIMIT :take")
                .param("project",project).param("take",limit+1);
        var rows = Pagination.bind(query,window).query((rs,n) -> (JsonNode)view(rs)).list();
        return pagination.page(rows,limit,window,scope,node -> new Pagination.Position(
                OffsetDateTime.parse(node.path("createdAt").asString()), UUID.fromString(node.path("id").asString())));
    }

    @Transactional
    public void revoke(UUID id, String member, UUID correlation) {
        UUID project = store.jdbc.sql("SELECT project_id FROM invariant.api_tokens WHERE id=:id")
                .param("id",id).query(UUID.class).optional().orElseThrow(ApiError::notFound);
        projects.lock(project);
        if (store.jdbc.sql("UPDATE invariant.api_tokens SET revoked_at=clock_timestamp() WHERE id=:id AND revoked_at IS NULL")
                .param("id",id).update() == 1) {
            audit(project,member,correlation,id,"CI_TOKEN_REVOKED");
        }
    }

    private void audit(UUID project, String member, UUID correlation, UUID token, String event) {
        store.jdbc.sql("""
                INSERT INTO invariant.credential_audit_events(project_id,id,actor_type,actor_key,event_type,subject_id,correlation_id)
                VALUES(:project,:id,'MEMBER',:member,:event,:token,:correlation)
                """).param("project",project).param("id",UUID.randomUUID()).param("member",member)
                .param("event",event).param("token",token).param("correlation",correlation).update();
    }

    private static ObjectNode view(java.sql.ResultSet rs) throws java.sql.SQLException {
        var token = JSON.createObjectNode().put("id",uuid(rs,"id").toString())
                .put("projectId",uuid(rs,"project_id").toString()).put("name",rs.getString("name"))
                .put("createdAt",time(rs,"created_at")).put("expiresAt",time(rs,"expires_at"))
                .put("revokedAt",time(rs,"revoked_at"));
        var scopes = token.putArray("scopes");
        for (String scope : rs.getString("scopes").split(",")) scopes.add(scope);
        return token;
    }
}
