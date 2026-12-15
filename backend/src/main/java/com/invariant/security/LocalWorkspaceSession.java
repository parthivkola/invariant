package com.invariant.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;

import com.invariant.api.ApiError;
import com.invariant.api.ApiInput;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile("local-workspace & !hosted")
class LocalWorkspaceSession {
    private final byte[] secret;
    private final HttpSessionSecurityContextRepository sessions;
    private final HttpSessionCsrfTokenRepository csrfTokens;

    LocalWorkspaceSession(@Value("${INVARIANT_LOCAL_WORKSPACE_KEY:}") String key,
                          @Value("${server.address}") String address,
                          HttpSessionSecurityContextRepository sessions, HttpSessionCsrfTokenRepository csrfTokens) {
        if (!"127.0.0.1".equals(address) || key.strip().length() < 24) {
            throw new IllegalStateException("The local workspace requires 127.0.0.1 and INVARIANT_LOCAL_WORKSPACE_KEY (24+ characters).");
        }
        this.secret = key.getBytes(StandardCharsets.UTF_8);
        this.sessions = sessions;
        this.csrfTokens = csrfTokens;
    }

    @PostMapping(value = WorkspaceSecurity.SESSION_ENDPOINT, consumes = MediaType.APPLICATION_JSON_VALUE)
    Map<String, String> login(HttpServletRequest request, HttpServletResponse response) throws java.io.IOException {
        var input = ApiInput.object(ApiInput.body(request), "", "key");
        String supplied = ApiInput.text(input.path("key"), "/key", true);
        if (!MessageDigest.isEqual(secret, supplied.getBytes(StandardCharsets.UTF_8))) {
            throw ApiError.invalidCredential();
        }

        // Replace any previous session so authentication and CSRF state start together.
        var previous = request.getSession(false);
        if (previous != null) {
            previous.invalidate();
        }
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                "local-workspace", null, List.of(new SimpleGrantedAuthority("ROLE_WORKSPACE_MEMBER"))));
        sessions.saveContext(context, request, response);
        var token = csrfTokens.generateToken(request);
        csrfTokens.saveToken(token, request, response);
        response.setHeader("Cache-Control", "no-store");
        return Map.of("csrfToken", token.getToken());
    }
}
