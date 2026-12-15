package com.invariant.security;

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import com.invariant.api.ApiError;
import com.invariant.api.ApiInput;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile("hosted")
class WorkspaceMembershipController {
    private final WorkspaceDirectory directory;

    WorkspaceMembershipController(WorkspaceDirectory directory) {
        this.directory = directory;
    }

    @PostMapping(value="/api/v1/workspaces/invitations/accept", consumes="application/json")
    WorkspaceSessionController.Selection accept(Authentication auth, HttpServletRequest request) throws IOException {
        var input = ApiInput.object(ApiInput.body(request), "", "token");
        UUID workspace = directory.accept(HostedWorkspace.verified(auth.getPrincipal()),
                ApiInput.text(input.path("token"), "/token", true));
        request.getSession().setAttribute(HostedWorkspace.SELECTED, workspace);
        return new WorkspaceSessionController.Selection(workspace);
    }

    @PostMapping(value="/api/v1/workspaces/{id}/invitations", consumes="application/json")
    ResponseEntity<WorkspaceDirectory.Invitation> invite(@PathVariable String id, Authentication auth,
                                                         HttpServletRequest request) throws IOException {
        UUID workspace = owner(auth, id);
        var input = ApiInput.object(ApiInput.body(request), "", "email");
        String email = ApiInput.text(input.path("email"), "/email", true).strip().toLowerCase(Locale.ROOT);
        if (email.length() > 254 || !email.matches("[^@\\s]+@[^@\\s]+")) {
            throw ApiError.invalid("/email", "INVALID_EMAIL");
        }
        return ResponseEntity.status(201).header("Cache-Control", "no-store").body(directory.invite(workspace, email));
    }

    @DeleteMapping("/api/v1/workspaces/{id}/invitations/{invite}")
    ResponseEntity<Void> revokeInvite(@PathVariable String id, @PathVariable String invite, Authentication auth) {
        directory.revokeInvitation(owner(auth, id), ApiInput.id(invite));
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/api/v1/workspaces/{id}/members")
    List<WorkspaceDirectory.Member> members(@PathVariable String id, Authentication auth) {
        return directory.members(owner(auth, id));
    }

    @DeleteMapping("/api/v1/workspaces/{id}/members/{member}")
    ResponseEntity<Void> revokeMember(@PathVariable String id, @PathVariable String member, Authentication auth) {
        directory.revokeMember(owner(auth, id), ApiInput.id(member));
        return ResponseEntity.noContent().build();
    }

    private UUID owner(Authentication auth, String id) {
        UUID workspace = ApiInput.id(id);
        directory.access(HostedWorkspace.verified(auth.getPrincipal()), workspace).requireOwner();
        return workspace;
    }
}
