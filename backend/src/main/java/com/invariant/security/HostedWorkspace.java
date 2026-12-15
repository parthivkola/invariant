package com.invariant.security;

import java.util.UUID;

import com.invariant.api.ApiError;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;

public final class HostedWorkspace {
    public static final UUID LOCAL = UUID.fromString("00000000-0000-0000-0000-000000000001");
    static final String SELECTED = HostedWorkspace.class.getName() + ".selected";
    static final String ACCESS = HostedWorkspace.class.getName() + ".access";

    private HostedWorkspace() {}

    public record Access(UUID workspaceId, boolean owner) {
        void requireOwner() {
            if (!owner) throw ApiError.forbidden();
        }
    }

    public static UUID projectWorkspace(HttpServletRequest request) {
        return request.getAttribute(ACCESS) instanceof Access access ? access.workspaceId() : LOCAL;
    }

    static OidcUser verified(Object principal) {
        if (principal instanceof OidcUser user && Boolean.TRUE.equals(user.getEmailVerified())
                && user.getEmail() != null && user.getIdToken().getExpiresAt() != null
                && user.getIdToken().getExpiresAt().isAfter(java.time.Instant.now())) {
            return user;
        }
        throw ApiError.invalidCredential();
    }
}
