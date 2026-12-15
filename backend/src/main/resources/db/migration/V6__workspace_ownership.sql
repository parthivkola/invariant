CREATE TABLE invariant.workspaces (
    id uuid PRIMARY KEY,
    name text NOT NULL CHECK (btrim(name) <> ''),
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE invariant.workspace_users (
    id uuid PRIMARY KEY,
    oidc_issuer text NOT NULL CHECK (btrim(oidc_issuer) <> ''),
    oidc_subject text NOT NULL CHECK (btrim(oidc_subject) <> ''),
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (oidc_issuer, oidc_subject)
);

CREATE TABLE invariant.workspace_memberships (
    workspace_id uuid NOT NULL REFERENCES invariant.workspaces (id),
    user_id uuid NOT NULL REFERENCES invariant.workspace_users (id),
    role text NOT NULL CHECK (role IN ('OWNER', 'MEMBER')),
    created_at timestamptz NOT NULL DEFAULT now(),
    revoked_at timestamptz,
    PRIMARY KEY (workspace_id, user_id)
);

CREATE INDEX workspace_memberships_active_user_idx
    ON invariant.workspace_memberships (user_id, workspace_id) WHERE revoked_at IS NULL;

-- Existing projects belong to the private pilot workspace until explicitly migrated.
INSERT INTO invariant.workspaces (id, name)
VALUES ('00000000-0000-0000-0000-000000000001', 'Local workspace');

ALTER TABLE invariant.projects
    ADD COLUMN workspace_id uuid REFERENCES invariant.workspaces (id);

UPDATE invariant.projects
SET workspace_id = '00000000-0000-0000-0000-000000000001';

ALTER TABLE invariant.projects ALTER COLUMN workspace_id SET NOT NULL;

CREATE INDEX projects_workspace_list_idx
    ON invariant.projects (workspace_id, created_at DESC, id DESC);
