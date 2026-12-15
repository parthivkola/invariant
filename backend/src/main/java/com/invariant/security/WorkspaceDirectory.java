package com.invariant.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import com.invariant.api.ApiError;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Profile("hosted")
class WorkspaceDirectory {
    record Workspace(UUID id, String name, String role) {}

    private final JdbcClient jdbc;

    WorkspaceDirectory(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    List<Workspace> list(OidcUser user) {
        return jdbc.sql("""
                SELECT w.id, w.name, m.role FROM invariant.workspace_users u
                JOIN invariant.workspace_memberships m ON m.user_id=u.id
                JOIN invariant.workspaces w ON w.id=m.workspace_id
                WHERE u.oidc_issuer=:issuer AND u.oidc_subject=:subject AND m.revoked_at IS NULL
                ORDER BY w.created_at, w.id
                """).param("issuer", user.getIssuer().toExternalForm()).param("subject", user.getSubject())
                .query((row, index) -> new Workspace(row.getObject(1, UUID.class), row.getString(2), row.getString(3)))
                .list();
    }

    HostedWorkspace.Access access(OidcUser user, UUID workspace) {
        return jdbc.sql("""
                SELECT m.role FROM invariant.workspace_users u
                JOIN invariant.workspace_memberships m ON m.user_id=u.id
                WHERE u.oidc_issuer=:issuer AND u.oidc_subject=:subject
                  AND m.workspace_id=:workspace AND m.revoked_at IS NULL
                """).param("issuer", user.getIssuer().toExternalForm()).param("subject", user.getSubject())
                .param("workspace", workspace).query(String.class).optional()
                .map(role -> new HostedWorkspace.Access(workspace, "OWNER".equals(role)))
                .orElseThrow(ApiError::forbidden);
    }

    @Transactional
    public UUID create(OidcUser user, String name) {
        UUID member = userId(user);
        // Lock the identity so simultaneous submissions cannot create multiple owner workspaces.
        jdbc.sql("SELECT id FROM invariant.workspace_users WHERE id=:id FOR UPDATE")
                .param("id", member).query(UUID.class).single();
        if (jdbc.sql("SELECT EXISTS (SELECT 1 FROM invariant.workspaces WHERE created_by=:member)")
                .param("member", member).query(Boolean.class).single()) {
            throw new ApiError(409, "WORKSPACE_LIMIT", "You already created a workspace.");
        }
        UUID workspace = UUID.randomUUID();
        jdbc.sql("INSERT INTO invariant.workspaces (id, name, created_by) VALUES (:id, :name, :member)")
                .param("id", workspace).param("name", name).param("member", member).update();
        jdbc.sql("INSERT INTO invariant.workspace_memberships (workspace_id,user_id,role) VALUES (:workspace,:user,'OWNER')")
                .param("workspace", workspace).param("user", member).update();
        return workspace;
    }

    record Invitation(UUID id, String token) {}
    record Member(UUID id, String role) {}

    List<Member> members(UUID workspace) {
        return jdbc.sql("""
                SELECT user_id, role FROM invariant.workspace_memberships
                WHERE workspace_id=:workspace AND revoked_at IS NULL ORDER BY created_at
                """).param("workspace", workspace)
                .query((row, index) -> new Member(row.getObject(1, UUID.class), row.getString(2))).list();
    }

    Invitation invite(UUID workspace, String email) {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO invariant.workspace_invitations (id,workspace_id,email,token_digest,expires_at)
                VALUES (:id,:workspace,:email,:digest,now()+interval '24 hours')
                """).param("id", id).param("workspace", workspace).param("email", email)
                .param("digest", digest(token)).update();
        return new Invitation(id, token);
    }

    @Transactional
    public UUID accept(OidcUser user, String token) {
        if (!token.matches("[A-Za-z0-9_-]{43}")) throw ApiError.notFound();
        // Consume a matching invitation and grant access in one transaction.
        UUID workspace = jdbc.sql("""
                UPDATE invariant.workspace_invitations SET used_at=clock_timestamp()
                WHERE token_digest=:digest AND email=:email AND used_at IS NULL AND revoked_at IS NULL
                  AND expires_at > clock_timestamp()
                RETURNING workspace_id
                """).param("digest", digest(token)).param("email", user.getEmail().toLowerCase(Locale.ROOT))
                .query(UUID.class).optional().orElseThrow(ApiError::notFound);
        jdbc.sql("""
                INSERT INTO invariant.workspace_memberships (workspace_id,user_id,role)
                VALUES (:workspace,:user,'MEMBER')
                ON CONFLICT (workspace_id,user_id) DO UPDATE SET revoked_at=NULL
                """).param("workspace", workspace).param("user", userId(user)).update();
        return workspace;
    }

    void revokeInvitation(UUID workspace, UUID invitation) {
        jdbc.sql("""
                UPDATE invariant.workspace_invitations SET revoked_at=clock_timestamp()
                WHERE workspace_id=:workspace AND id=:id AND used_at IS NULL AND revoked_at IS NULL
                """).param("workspace", workspace).param("id", invitation).update();
    }

    void revokeMember(UUID workspace, UUID member) {
        jdbc.sql("""
                UPDATE invariant.workspace_memberships SET revoked_at=clock_timestamp()
                WHERE workspace_id=:workspace AND user_id=:member AND role='MEMBER' AND revoked_at IS NULL
                """).param("workspace", workspace).param("member", member).update();
    }

    private static byte[] digest(String token) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    UUID userId(OidcUser user) {
        return jdbc.sql("""
                INSERT INTO invariant.workspace_users (id,oidc_issuer,oidc_subject)
                VALUES (:id,:issuer,:subject)
                ON CONFLICT (oidc_issuer,oidc_subject) DO UPDATE SET oidc_subject=excluded.oidc_subject
                RETURNING id
                """).param("id", UUID.randomUUID()).param("issuer", user.getIssuer().toExternalForm())
                .param("subject", user.getSubject()).query(UUID.class).single();
    }
}
