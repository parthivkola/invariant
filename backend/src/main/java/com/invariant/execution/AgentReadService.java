package com.invariant.execution;

import static com.invariant.execution.ExecutionStore.*;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.UUID;
import com.invariant.api.ApiError;
import com.invariant.api.Pagination;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

@Service
class AgentReadService {
    private static final String SELECT = """
            SELECT a.*, CASE WHEN a.revoked_at IS NOT NULL THEN 'REVOKED'
                WHEN a.expires_at <= clock_timestamp() THEN 'EXPIRED'
                WHEN a.last_seen_at IS NULL THEN 'AWAITING_HEARTBEAT'
                WHEN a.last_seen_at <= clock_timestamp()-interval '45 seconds' THEN 'OFFLINE'
                ELSE 'ONLINE' END AS state
            FROM invariant.execution_agents a
            WHERE EXISTS (SELECT 1 FROM invariant.agent_enrollments issued
                WHERE (issued.project_id,issued.issued_agent_id)=(a.project_id,a.id))
            """;
    private final ExecutionStore store;
    private final Pagination pagination;

    AgentReadService(ExecutionStore store, Pagination pagination) {
        this.store = store;
        this.pagination = pagination;
    }

    private record Row(UUID id, UUID project, UUID environment, OffsetDateTime created, ObjectNode view) {}

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Pagination.Page<JsonNode> list(UUID project, String take, String cursor, String session) {
        if (!store.jdbc.sql("SELECT EXISTS(SELECT 1 FROM invariant.projects WHERE id=:id)")
                .param("id",project).query(Boolean.class).single()) {
            throw ApiError.notFound();
        }
        int limit = pagination.limit(take);
        String scope = "agents:" + project + ":" + session;
        var window = pagination.decode(cursor,scope);
        var query = store.jdbc.sql(SELECT + " AND a.project_id=:id "
                + Pagination.conditions(window,"a"," AND ") + " ORDER BY a.created_at DESC,a.id DESC LIMIT :limit")
                .param("id",project).param("limit",limit+1);
        var page = pagination.page(Pagination.bind(query,window).query((rs,n) -> row(rs)).list(),
                limit,window,scope,item -> new Pagination.Position(item.created(),item.id()));
        return new Pagination.Page<>(page.items().stream().map(this::routing).toList(),page.nextCursor());
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public JsonNode read(UUID id) {
        return routing(store.jdbc.sql(SELECT + " AND a.id=:id").param("id",id)
                .query((rs,n) -> row(rs)).optional().orElseThrow(ApiError::notFound));
    }

    private JsonNode routing(Row row) {
        var environmentIds = row.view().putArray("environmentIds");
        if (row.environment() != null) {
            environmentIds.add(row.environment().toString());
        } else {
            store.jdbc.sql("""
                    SELECT environment_id FROM invariant.agent_environment_bindings
                    WHERE project_id=:project AND agent_id=:id ORDER BY environment_id
                    """).param("project",row.project()).param("id",row.id()).query(UUID.class).list()
                    .forEach(id -> environmentIds.add(id.toString()));
        }
        var readiness = row.view().putArray("readiness");
        store.jdbc.sql("""
                SELECT environment_id,ready,reason_code FROM invariant.agent_environment_readiness
                WHERE project_id=:project AND agent_id=:id ORDER BY environment_id
                """).param("project",row.project()).param("id",row.id()).query((rs,n) -> {
            var state = readiness.addObject().put("environmentId",rs.getString("environment_id"))
                    .put("state",rs.getBoolean("ready") ? "READY" : "MISCONFIGURED");
            if (rs.getString("reason_code") != null) {
                state.put("reasonCode",rs.getString("reason_code"));
            }
            return state;
        }).list();
        return row.view();
    }

    private static Row row(ResultSet rs) throws SQLException {
        var view = JSON.createObjectNode().put("id",rs.getString("id")).put("projectId",rs.getString("project_id"))
                .put("name",rs.getString("name")).put("createdAt",time(rs,"created_at"))
                .put("runId",rs.getString("scoped_run_id")).put("state",rs.getString("state"))
                .put("lastSeenAt",time(rs,"last_seen_at")).put("agentVersion",rs.getString("agent_version"))
                .put("protocolVersion",rs.getInt("protocol_version"));
        return new Row(uuid(rs,"id"),uuid(rs,"project_id"),uuid(rs,"scoped_environment_id"),
                rs.getObject("created_at",OffsetDateTime.class),view);
    }
}
