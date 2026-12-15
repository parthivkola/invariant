CREATE TABLE invariant.project_llm_settings (
    project_id uuid PRIMARY KEY REFERENCES invariant.projects (id),
    provider_name text NOT NULL CHECK (btrim(provider_name) <> ''),
    endpoint_url text NOT NULL CHECK (btrim(endpoint_url) <> ''),
    model text NOT NULL CHECK (btrim(model) <> ''),
    api_key_nonce bytea,
    api_key_ciphertext bytea,
    row_version bigint NOT NULL DEFAULT 1 CHECK (row_version > 0),
    updated_at timestamptz NOT NULL DEFAULT now(),
    CHECK ((api_key_nonce IS NULL) = (api_key_ciphertext IS NULL)),
    CHECK (api_key_nonce IS NULL OR octet_length(api_key_nonce) = 12)
);
