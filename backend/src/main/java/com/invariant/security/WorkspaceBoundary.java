package com.invariant.security;

import java.util.Map;
import java.util.UUID;

import com.invariant.api.ApiError;
import com.invariant.api.ApiInput;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class WorkspaceBoundary implements WebMvcConfigurer {
    private static final Map<String, String> PROJECT_RESOURCES = Map.of(
            "environments", "environments", "test-cases", "test_cases",
            "baselines", "baseline_revisions", "runs", "runs", "results", "run_cases",
            "agents", "execution_agents", "agent-enrollments", "agent_enrollments", "ci-tokens", "api_tokens");

    private final JdbcClient jdbc;
    private final ObjectProvider<WorkspaceDirectory> directory;

    WorkspaceBoundary(JdbcClient jdbc, ObjectProvider<WorkspaceDirectory> directory) {
        this.jdbc = jdbc;
        this.directory = directory;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new HandlerInterceptor() {
            @Override
            public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
                // The stateless agent and CI chains authenticate in their controllers before accessing data.
                var principal = request.getUserPrincipal();
                if (principal == null) return true;
                var path = request.getServletPath().substring("/api/v1/".length()).split("/");
                if (path[0].equals("session") || path[0].equals("workspaces")) return true;

                var access = new HostedWorkspace.Access(HostedWorkspace.LOCAL, true);
                if (principal instanceof OAuth2AuthenticationToken oauth) {
                    var user = HostedWorkspace.verified(oauth.getPrincipal());
                    access = browserAccess(request, user);
                }
                request.setAttribute(HostedWorkspace.ACCESS, access);
                authorize(path, request.getMethod(), access);
                return true;
            }
        }).addPathPatterns("/api/v1/**").excludePathPatterns("/api/v1/local-session");
    }

    private HostedWorkspace.Access browserAccess(HttpServletRequest request, OidcUser user) {
        String displayedWorkspace = request.getHeader("X-Invariant-Workspace");
        Object selected = request.getSession().getAttribute(HostedWorkspace.SELECTED);
        if (displayedWorkspace != null) {
            // Each tab keeps the workspace it displays even when another tab changes the session default.
            return directory.getObject().access(user, ApiInput.id(displayedWorkspace));
        }
        if (!(selected instanceof UUID workspace)) throw ApiError.forbidden();
        return directory.getObject().access(user, workspace);
    }

    private void authorize(String[] path, String method, HostedWorkspace.Access access) {
        boolean read = method.equals("GET") || method.equals("HEAD");
        String collection = path[0];
        if (path.length == 1 && (collection.equals("projects") || collection.equals("runs"))) {
            if (!read && collection.equals("projects")) access.requireOwner();
            return;
        }
        if (path.length < 2) throw ApiError.notFound();
        if (collection.equals("projects")) {
            requireProject(jdbc, access.workspaceId(), ApiInput.id(path[1]));
        } else if (collection.equals("local-execution") && path.length >= 3
                && access.workspaceId().equals(HostedWorkspace.LOCAL) && path[1].equals("runs")) {
            requireResource("runs", access.workspaceId(), ApiInput.id(path[2]));
        } else {
            String table = PROJECT_RESOURCES.get(collection);
            if (table == null) throw ApiError.notFound();
            requireResource(table, access.workspaceId(), ApiInput.id(path[1]));
        }

        if ((!read && (collection.equals("agents") || collection.equals("agent-enrollments")
                || collection.equals("ci-tokens") || (collection.equals("projects") && path.length == 2)))
                || (path.length >= 3 && (path[2].equals("ci-tokens") || path[2].equals("agent-enrollments")
                || path[2].equals("llm-settings")))) {
            access.requireOwner();
        }
    }

    private void requireResource(String table, UUID workspace, UUID id) {
        // Table names come from the fixed route map, never from the request.
        require(jdbc.sql("SELECT EXISTS (SELECT 1 FROM invariant." + table + " r"
                        + " JOIN invariant.projects p ON p.id=r.project_id WHERE r.id=:id AND p.workspace_id=:workspace)"),
                workspace, id);
    }

    public static void requireProject(JdbcClient jdbc, UUID workspace, UUID id) {
        require(jdbc.sql("SELECT EXISTS (SELECT 1 FROM invariant.projects WHERE id=:id AND workspace_id=:workspace)"),
                workspace, id);
    }

    private static void require(JdbcClient.StatementSpec query, UUID workspace, UUID id) {
        if (!query.param("id", id).param("workspace", workspace).query(Boolean.class).single()) {
            throw ApiError.notFound();
        }
    }
}
