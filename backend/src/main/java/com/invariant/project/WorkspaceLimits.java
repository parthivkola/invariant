package com.invariant.project;

import java.util.UUID;

import com.invariant.api.ApiError;
import com.invariant.security.HostedWorkspace;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
public final class WorkspaceLimits {
    private final JdbcClient jdbc;

    WorkspaceLimits(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void requireProjectCapacity(UUID workspace) {
        if (workspace.equals(HostedWorkspace.LOCAL)) return;
        lock(workspace);
        long count = jdbc.sql("SELECT count(*) FROM invariant.projects WHERE workspace_id=:workspace")
                .param("workspace", workspace).query(Long.class).single();
        if (count >= 10) throw exceeded("This workspace has reached its project limit.");
    }

    public boolean requireRunCapacity(UUID project) {
        UUID workspace = workspace(project);
        if (workspace.equals(HostedWorkspace.LOCAL)) return false;
        lock(workspace);
        long active = jdbc.sql("""
                SELECT count(*) FROM invariant.runs r JOIN invariant.projects p ON p.id=r.project_id
                WHERE p.workspace_id=:workspace AND r.completed_at IS NULL
                """).param("workspace", workspace).query(Long.class).single();
        if (active >= 3) throw exceeded("Wait for an active run to finish before submitting another.");
        return true;
    }

    public int claimCapacity(UUID project, int requested) {
        UUID workspace = workspace(project);
        if (workspace.equals(HostedWorkspace.LOCAL) || requested <= 0) return requested;
        lock(workspace);
        int held = jdbc.sql("""
                SELECT count(*) FROM invariant.execution_tasks t JOIN invariant.projects p ON p.id=t.project_id
                WHERE p.workspace_id=:workspace AND t.lease_expires_at > clock_timestamp()
                """).param("workspace", workspace).query(Integer.class).single();
        return Math.max(0, Math.min(requested, 10 - held));
    }

    private UUID workspace(UUID project) {
        return jdbc.sql("SELECT workspace_id FROM invariant.projects WHERE id=:project")
                .param("project", project).query(UUID.class).optional().orElseThrow(ApiError::notFound);
    }

    private void lock(UUID workspace) {
        // Admission and claims use this lock after the project lock when they already hold one.
        jdbc.sql("SELECT id FROM invariant.workspaces WHERE id=:workspace FOR UPDATE")
                .param("workspace", workspace).query(UUID.class).optional().orElseThrow(ApiError::notFound);
    }

    private static ApiError exceeded(String message) {
        return new ApiError(409, "WORKSPACE_LIMIT", message);
    }
}
