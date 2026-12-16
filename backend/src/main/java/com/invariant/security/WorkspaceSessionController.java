package com.invariant.security;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

import com.invariant.api.ApiError;
import com.invariant.api.ApiInput;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class WorkspaceSessionController {
    record Session(boolean hosted, boolean publicRegistration, String csrfToken, UUID activeWorkspace,
                   List<WorkspaceDirectory.Workspace> workspaces) {}
    record Selection(UUID id) {}

    private final boolean hosted;
    private final boolean publicRegistration;
    private final HttpSessionCsrfTokenRepository csrf;
    private final ObjectProvider<WorkspaceDirectory> directory;

    WorkspaceSessionController(@Value("${invariant.hosted:false}") boolean hosted,
                               @Value("${invariant.public-registration:false}") boolean publicRegistration,
                               HttpSessionCsrfTokenRepository csrf, ObjectProvider<WorkspaceDirectory> directory) {
        this.hosted = hosted;
        this.publicRegistration = hosted && publicRegistration;
        this.csrf = csrf;
        this.directory = directory;
    }

    @GetMapping("/api/v1/session")
    Session session(Authentication auth, HttpServletRequest request, HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        if (auth == null) return new Session(hosted, publicRegistration, null, null, List.of());
        if (!hosted) return new Session(false, false, csrf.loadDeferredToken(request, response).get().getToken(), null, List.of());

        org.springframework.security.oauth2.core.oidc.user.OidcUser user;
        try {
            user = HostedWorkspace.verified(auth.getPrincipal());
        } catch (ApiError invalid) {
            request.getSession().invalidate();
            return new Session(true, publicRegistration, null, null, List.of());
        }
        var workspaces = directory.getObject().list(user);
        Object selection = request.getSession().getAttribute(HostedWorkspace.SELECTED);
        UUID selected = workspaces.stream().map(WorkspaceDirectory.Workspace::id).filter(id -> id.equals(selection))
                .findFirst().orElse(workspaces.size() == 1 ? workspaces.getFirst().id() : null);
        request.getSession().setAttribute(HostedWorkspace.SELECTED, selected);
        return new Session(true, publicRegistration, csrf.loadDeferredToken(request, response).get().getToken(), selected, workspaces);
    }

    @PostMapping(value="/api/v1/workspaces", consumes="application/json")
    Selection create(Authentication auth, HttpServletRequest request) throws IOException {
        if (!hosted) throw ApiError.notFound();
        var input = ApiInput.object(ApiInput.body(request), "", "name");
        String name = ApiInput.text(input.path("name"), "/name", true).strip();
        if (name.isEmpty() || name.length() > 100) throw ApiError.invalid("/name", "INVALID_NAME");
        UUID id = directory.getObject().create(HostedWorkspace.verified(auth.getPrincipal()), name);
        request.getSession().setAttribute(HostedWorkspace.SELECTED, id);
        return new Selection(id);
    }

    @PostMapping(value="/api/v1/workspaces/select", consumes="application/json")
    Selection select(Authentication auth, HttpServletRequest request) throws IOException {
        if (!hosted) throw ApiError.notFound();
        var input = ApiInput.object(ApiInput.body(request), "", "id");
        UUID id = ApiInput.id(ApiInput.text(input.path("id"), "/id", true));
        directory.getObject().access(HostedWorkspace.verified(auth.getPrincipal()), id);
        request.getSession().setAttribute(HostedWorkspace.SELECTED, id);
        return new Selection(id);
    }
}
