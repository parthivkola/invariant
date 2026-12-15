ALTER TABLE invariant.workspaces
    ADD COLUMN created_by uuid UNIQUE REFERENCES invariant.workspace_users (id);

CREATE TABLE invariant.workspace_invitations (
    id uuid PRIMARY KEY,
    workspace_id uuid NOT NULL REFERENCES invariant.workspaces (id),
    email text NOT NULL,
    token_digest invariant.digest32 NOT NULL UNIQUE,
    expires_at timestamptz NOT NULL,
    used_at timestamptz,
    revoked_at timestamptz
);
