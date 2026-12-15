-- Invariant MVP physical schema draft. Apply to a fresh PostgreSQL database.
BEGIN;

CREATE SCHEMA invariant;
SET LOCAL search_path = invariant, pg_catalog;

CREATE DOMAIN git_sha AS text
    CHECK (VALUE ~ '^([0-9a-f]{40}|[0-9a-f]{64})$');

-- Digests are stored as bytes. These columns never hold bearer credentials.
CREATE DOMAIN digest32 AS bytea CHECK (octet_length(VALUE) = 32);
CREATE DOMAIN jsonb_object AS jsonb CHECK (jsonb_typeof(VALUE) = 'object');

CREATE TYPE environment_role AS ENUM ('KNOWN_GOOD', 'CANDIDATE');
CREATE TYPE approval_state AS ENUM ('DRAFT', 'APPROVED', 'RETIRED');
CREATE TYPE execution_mode AS ENUM ('CAPTURE', 'REPLAY');
CREATE TYPE run_state AS ENUM ('QUEUED', 'RUNNING', 'COMPLETED', 'ERROR');
CREATE TYPE verdict AS ENUM ('PASS', 'FAIL', 'INCONCLUSIVE', 'ERROR');
CREATE TYPE task_state AS ENUM ('PENDING', 'RUNNING', 'SUCCEEDED', 'RETRY_WAIT', 'TERMINAL_ERROR');
CREATE TYPE sample_phase AS ENUM ('FUNCTIONAL', 'WARM_UP', 'MEASURED');
CREATE TYPE attempt_state AS ENUM ('RUNNING', 'OBSERVED', 'EXECUTION_ERROR', 'LEASE_LOST');
CREATE TYPE request_state AS ENUM ('NOT_SENT', 'MAY_HAVE_REACHED_TARGET');
CREATE TYPE body_state AS ENUM ('JSON', 'EMPTY', 'REDACTED', 'INVALID_JSON', 'UNSUPPORTED_CONTENT_TYPE', 'TRUNCATED');
CREATE TYPE finding_severity AS ENUM ('BREAKING', 'WARNING', 'INFO', 'INCONCLUSIVE');
CREATE TYPE review_disposition AS ENUM (
    'REJECT_UNINTENDED_REGRESSION', 'ACCEPT_INTENTIONAL_CHANGE',
    'IGNORE_DOCUMENTED_DIFFERENCE', 'INVESTIGATE'
);
CREATE TYPE actor_kind AS ENUM ('MEMBER', 'CI');
CREATE TYPE ci_scope AS ENUM ('runs:submit', 'runs:read', 'agents:bootstrap');
CREATE TYPE diagnosis_state AS ENUM ('QUEUED', 'RUNNING', 'COMPLETED', 'INSUFFICIENT_EVIDENCE', 'ERROR');
CREATE TYPE outbox_kind AS ENUM ('TASK_DISPATCH', 'TASK_TERMINAL_ERROR', 'DIAGNOSIS_REQUESTED');

CREATE TABLE projects (
    id uuid PRIMARY KEY,
    name text NOT NULL CHECK (btrim(name) <> ''),
    description text NOT NULL DEFAULT '',
    row_version bigint NOT NULL DEFAULT 1 CHECK (row_version > 0),
    created_at timestamptz NOT NULL DEFAULT now(),
    redaction_revision_id uuid NOT NULL,
    timeout_ms integer NOT NULL DEFAULT 5000 CHECK (timeout_ms > 0),
    concurrency smallint NOT NULL DEFAULT 5 CHECK (concurrency BETWEEN 1 AND 10),
    response_cap_bytes integer NOT NULL DEFAULT 1048576 CHECK (response_cap_bytes BETWEEN 1 AND 1048576),
    retention_days integer NOT NULL DEFAULT 30 CHECK (retention_days > 0),
    mutations_enabled boolean NOT NULL DEFAULT false,
    latency_gate_enabled boolean NOT NULL DEFAULT false,
    diagnosis_enabled boolean NOT NULL DEFAULT false
);

-- Provider keys are encrypted by the backend before they reach this table.
CREATE TABLE project_llm_settings (
    project_id uuid PRIMARY KEY REFERENCES projects (id),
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

CREATE TABLE redaction_policy_revisions (
    project_id uuid NOT NULL REFERENCES projects (id),
    id uuid NOT NULL,
    revision_no integer NOT NULL CHECK (revision_no > 0),
    format_version integer NOT NULL CHECK (format_version > 0),
    rules jsonb_object NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (project_id, id),
    UNIQUE (project_id, revision_no)
);

-- A new project and its initial policy belong to the same transaction.
ALTER TABLE projects ADD CONSTRAINT projects_redaction_revision_fk
    FOREIGN KEY (id, redaction_revision_id) REFERENCES redaction_policy_revisions (project_id, id)
    DEFERRABLE INITIALLY DEFERRED;

CREATE TABLE environments (
    project_id uuid NOT NULL REFERENCES projects (id),
    id uuid NOT NULL,
    alias text NOT NULL CHECK (btrim(alias) <> ''),
    alias_key text NOT NULL CHECK (btrim(alias_key) <> ''),
    row_version bigint NOT NULL DEFAULT 1 CHECK (row_version > 0),
    created_at timestamptz NOT NULL DEFAULT now(),
    retired_at timestamptz,
    PRIMARY KEY (project_id, id),
    UNIQUE (id),
    UNIQUE (project_id, alias_key)
);

CREATE TABLE environment_revisions (
    project_id uuid NOT NULL,
    environment_id uuid NOT NULL,
    revision_no integer NOT NULL CHECK (revision_no > 0),
    alias_snapshot text NOT NULL CHECK (btrim(alias_snapshot) <> ''),
    role environment_role NOT NULL,
    base_url text,
    allowed_hosts text[] NOT NULL CHECK (cardinality(allowed_hosts) > 0 AND array_position(allowed_hosts, NULL) IS NULL),
    secret_refs text[] NOT NULL DEFAULT '{}' CHECK (array_position(secret_refs, NULL) IS NULL),
    timeout_ms integer CHECK (timeout_ms > 0),
    concurrency smallint CHECK (concurrency BETWEEN 1 AND 10),
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (project_id, environment_id, revision_no),
    FOREIGN KEY (project_id, environment_id) REFERENCES environments (project_id, id)
);

CREATE TABLE test_cases (
    project_id uuid NOT NULL REFERENCES projects (id),
    id uuid NOT NULL,
    name_key text NOT NULL CHECK (btrim(name_key) <> ''),
    row_version bigint NOT NULL DEFAULT 1 CHECK (row_version > 0),
    created_at timestamptz NOT NULL DEFAULT now(),
    retired_at timestamptz,
    PRIMARY KEY (project_id, id),
    UNIQUE (id),
    UNIQUE (project_id, name_key)
);

CREATE TABLE test_case_revisions (
    project_id uuid NOT NULL,
    id uuid NOT NULL,
    test_case_id uuid NOT NULL,
    revision_no integer NOT NULL CHECK (revision_no > 0),
    name text NOT NULL CHECK (btrim(name) <> ''),
    method text NOT NULL CHECK (method IN ('GET', 'HEAD', 'OPTIONS', 'POST', 'PUT', 'PATCH', 'DELETE')),
    path text NOT NULL CHECK (path LIKE '/%' AND path NOT LIKE '//%'),
    query_pairs jsonb NOT NULL DEFAULT '[]' CHECK (jsonb_typeof(query_pairs) = 'array'),
    headers jsonb_object NOT NULL DEFAULT '{}',
    request_body jsonb,
    explicit_schema jsonb CHECK (jsonb_typeof(explicit_schema) IN ('object', 'boolean')),
    fixture_format_version integer NOT NULL CHECK (fixture_format_version > 0),
    comparison_policy_revision_id uuid NOT NULL UNIQUE,
    comparison_policy jsonb_object NOT NULL,
    is_mandatory boolean NOT NULL DEFAULT true,
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (project_id, id),
    UNIQUE (project_id, test_case_id, revision_no),
    UNIQUE (project_id, test_case_id, id),
    FOREIGN KEY (project_id, test_case_id) REFERENCES test_cases (project_id, id)
);

CREATE TABLE ci_identities (
    project_id uuid NOT NULL REFERENCES projects (id),
    id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (project_id, id)
);

CREATE TABLE api_tokens (
    project_id uuid NOT NULL,
    id uuid NOT NULL,
    ci_identity_id uuid NOT NULL,
    name text NOT NULL CHECK (btrim(name) <> ''),
    token_digest digest32 NOT NULL UNIQUE,
    scopes ci_scope[] NOT NULL CHECK (cardinality(scopes) > 0 AND array_position(scopes, NULL) IS NULL),
    created_at timestamptz NOT NULL DEFAULT now(),
    expires_at timestamptz NOT NULL CHECK (expires_at > created_at),
    revoked_at timestamptz CHECK (revoked_at >= created_at),
    PRIMARY KEY (project_id, id),
    UNIQUE (id),
    FOREIGN KEY (project_id, ci_identity_id) REFERENCES ci_identities (project_id, id)
);

CREATE TABLE baseline_revisions (
    project_id uuid NOT NULL REFERENCES projects (id),
    id uuid NOT NULL,
    previous_baseline_id uuid CHECK (previous_baseline_id <> id),
    state approval_state NOT NULL DEFAULT 'DRAFT',
    row_version bigint NOT NULL DEFAULT 1 CHECK (row_version > 0),
    name text CHECK (btrim(name) <> ''),
    name_key text CHECK (btrim(name_key) <> ''),
    approved_by text,
    rationale text CHECK (btrim(rationale) <> ''),
    created_at timestamptz NOT NULL DEFAULT now(),
    approved_at timestamptz CHECK (approved_at >= created_at),
    retired_at timestamptz CHECK (retired_at >= approved_at),
    PRIMARY KEY (project_id, id),
    UNIQUE (id),
    UNIQUE (project_id, name_key),
    FOREIGN KEY (project_id, previous_baseline_id) REFERENCES baseline_revisions (project_id, id),
    CHECK (
        (state = 'DRAFT' AND name IS NULL AND name_key IS NULL AND approved_by IS NULL
            AND rationale IS NULL AND approved_at IS NULL)
        OR
        (state IN ('APPROVED', 'RETIRED') AND name IS NOT NULL AND name_key IS NOT NULL
            AND approved_by IS NOT NULL AND rationale IS NOT NULL AND approved_at IS NOT NULL)
    ),
    CHECK ((state = 'RETIRED') = (retired_at IS NOT NULL))
);

CREATE TABLE runs (
    project_id uuid NOT NULL,
    id uuid NOT NULL,
    baseline_id uuid NOT NULL,
    mode execution_mode NOT NULL,
    environment_id uuid NOT NULL,
    environment_revision_no integer NOT NULL,
    redaction_revision_id uuid NOT NULL,
    comparison_engine_version text NOT NULL,
    ci_identity_id uuid,
    member_subject text,
    commit_sha git_sha NOT NULL,
    declared_testbed jsonb_object NOT NULL,
    status run_state NOT NULL DEFAULT 'QUEUED',
    verdict verdict,
    reason_code text,
    timeout_ms integer NOT NULL CHECK (timeout_ms > 0),
    concurrency smallint NOT NULL CHECK (concurrency BETWEEN 1 AND 10),
    response_cap_bytes integer NOT NULL CHECK (response_cap_bytes BETWEEN 1 AND 1048576),
    retention_days integer NOT NULL CHECK (retention_days > 0),
    mutations_enabled boolean NOT NULL,
    latency_gate_enabled boolean NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    deadline_at timestamptz NOT NULL CHECK (deadline_at > created_at),
    completed_at timestamptz CHECK (completed_at >= created_at),
    PRIMARY KEY (project_id, id),
    UNIQUE (id),
    UNIQUE (project_id, id, environment_id),
    UNIQUE (project_id, id, commit_sha),
    FOREIGN KEY (project_id, baseline_id) REFERENCES baseline_revisions (project_id, id),
    FOREIGN KEY (project_id, environment_id, environment_revision_no)
        REFERENCES environment_revisions (project_id, environment_id, revision_no),
    FOREIGN KEY (project_id, redaction_revision_id) REFERENCES redaction_policy_revisions (project_id, id),
    FOREIGN KEY (project_id, ci_identity_id) REFERENCES ci_identities (project_id, id),
    CHECK (num_nonnulls(ci_identity_id, member_subject) = 1),
    CHECK (mode = 'REPLAY' OR ci_identity_id IS NULL),
    CHECK ((status IN ('COMPLETED', 'ERROR')) = (completed_at IS NOT NULL)),
    CHECK ((mode = 'REPLAY' AND completed_at IS NOT NULL) = (verdict IS NOT NULL))
);

CREATE UNIQUE INDEX runs_one_capture_per_baseline
    ON runs (project_id, baseline_id) WHERE mode = 'CAPTURE';

-- One public case result per run and fixture. Each case has at least one task.
CREATE TABLE run_cases (
    project_id uuid NOT NULL,
    run_id uuid NOT NULL,
    id uuid NOT NULL,
    test_case_id uuid NOT NULL,
    fixture_revision_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    latency_summary jsonb_object,
    case_verdict verdict,
    PRIMARY KEY (project_id, id),
    UNIQUE (id),
    UNIQUE (project_id, run_id, test_case_id),
    UNIQUE (project_id, run_id, id),
    UNIQUE (project_id, run_id, id, fixture_revision_id),
    FOREIGN KEY (project_id, run_id) REFERENCES runs (project_id, id),
    FOREIGN KEY (project_id, test_case_id, fixture_revision_id)
        REFERENCES test_case_revisions (project_id, test_case_id, id)
);

CREATE TABLE run_evidence_retention (
    project_id uuid NOT NULL,
    run_id uuid NOT NULL,
    purge_after timestamptz NOT NULL,
    purged_at timestamptz CHECK (purged_at >= purge_after),
    PRIMARY KEY (project_id, run_id),
    FOREIGN KEY (project_id, run_id) REFERENCES runs (project_id, id)
);

CREATE TABLE execution_agents (
    project_id uuid NOT NULL REFERENCES projects (id),
    id uuid NOT NULL,
    name text NOT NULL CHECK (btrim(name) <> ''),
    credential_digest digest32 NOT NULL UNIQUE,
    scoped_run_id uuid,
    scoped_environment_id uuid,
    bindings_version bigint NOT NULL DEFAULT 1 CHECK (bindings_version > 0),
    protocol_version integer NOT NULL CHECK (protocol_version > 0),
    agent_version text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    expires_at timestamptz CHECK (expires_at > created_at),
    receipt_expires_at timestamptz CHECK (receipt_expires_at > expires_at),
    revoked_at timestamptz CHECK (revoked_at >= created_at),
    last_seen_at timestamptz,
    PRIMARY KEY (project_id, id),
    UNIQUE (id),
    FOREIGN KEY (project_id, scoped_run_id, scoped_environment_id) REFERENCES runs (project_id, id, environment_id),
    CHECK (num_nonnulls(scoped_run_id, scoped_environment_id, expires_at, receipt_expires_at) IN (0, 4))
);

CREATE UNIQUE INDEX execution_agents_one_current_per_run
    ON execution_agents (project_id, scoped_run_id) WHERE scoped_run_id IS NOT NULL AND revoked_at IS NULL;

-- Shared fallback counter when Redis is unavailable.
CREATE TABLE agent_claim_windows (
    project_id uuid NOT NULL,
    agent_id uuid NOT NULL,
    window_start bigint NOT NULL CHECK (window_start >= 0),
    polls integer NOT NULL CHECK (polls > 0),
    PRIMARY KEY (project_id, agent_id),
    FOREIGN KEY (project_id, agent_id) REFERENCES execution_agents (project_id, id)
);

-- Routing for persistent agents. The run scope itself supplies the ephemeral binding.
CREATE TABLE agent_environment_bindings (
    project_id uuid NOT NULL,
    agent_id uuid NOT NULL,
    environment_id uuid NOT NULL,
    PRIMARY KEY (project_id, agent_id, environment_id),
    FOREIGN KEY (project_id, agent_id) REFERENCES execution_agents (project_id, id),
    FOREIGN KEY (project_id, environment_id) REFERENCES environments (project_id, id)
);

CREATE TABLE agent_environment_readiness (
    project_id uuid NOT NULL,
    agent_id uuid NOT NULL,
    environment_id uuid NOT NULL,
    ready boolean NOT NULL,
    reason_code text,
    reported_at timestamptz NOT NULL,
    PRIMARY KEY (project_id, agent_id, environment_id),
    FOREIGN KEY (project_id, agent_id) REFERENCES execution_agents (project_id, id),
    FOREIGN KEY (project_id, environment_id) REFERENCES environments (project_id, id)
);

CREATE TABLE agent_enrollments (
    project_id uuid NOT NULL REFERENCES projects (id),
    id uuid NOT NULL,
    name text NOT NULL CHECK (btrim(name) <> ''),
    credential_digest digest32 NOT NULL UNIQUE,
    scoped_run_id uuid,
    scoped_environment_id uuid,
    created_at timestamptz NOT NULL DEFAULT now(),
    expires_at timestamptz NOT NULL CHECK (expires_at > created_at),
    invalidated_at timestamptz CHECK (invalidated_at >= created_at),
    consumed_at timestamptz CHECK (consumed_at >= created_at AND consumed_at < expires_at),
    issued_agent_id uuid,
    PRIMARY KEY (project_id, id),
    UNIQUE (id),
    UNIQUE (project_id, issued_agent_id),
    FOREIGN KEY (project_id, scoped_run_id, scoped_environment_id) REFERENCES runs (project_id, id, environment_id),
    FOREIGN KEY (project_id, issued_agent_id) REFERENCES execution_agents (project_id, id),
    CHECK ((consumed_at IS NULL) = (issued_agent_id IS NULL)),
    CHECK ((scoped_run_id IS NULL) = (scoped_environment_id IS NULL))
);

CREATE UNIQUE INDEX agent_enrollments_one_current_per_run
    ON agent_enrollments (project_id, scoped_run_id) WHERE scoped_run_id IS NOT NULL AND invalidated_at IS NULL;

CREATE TABLE agent_enrollment_environments (
    project_id uuid NOT NULL,
    enrollment_id uuid NOT NULL,
    environment_id uuid NOT NULL,
    PRIMARY KEY (project_id, enrollment_id, environment_id),
    FOREIGN KEY (project_id, enrollment_id) REFERENCES agent_enrollments (project_id, id),
    FOREIGN KEY (project_id, environment_id) REFERENCES environments (project_id, id)
);

CREATE TABLE execution_tasks (
    project_id uuid NOT NULL,
    id uuid NOT NULL,
    run_id uuid NOT NULL,
    run_case_id uuid NOT NULL,
    fixture_revision_id uuid NOT NULL,
    sample_index integer NOT NULL CHECK (sample_index >= 0),
    sample_phase sample_phase NOT NULL DEFAULT 'FUNCTIONAL',
    is_mutation boolean NOT NULL,
    state task_state NOT NULL DEFAULT 'PENDING',
    created_at timestamptz NOT NULL DEFAULT now(),
    dispatch_ready_at timestamptz,
    next_attempt_at timestamptz,
    attempt_count smallint NOT NULL DEFAULT 0 CHECK (attempt_count BETWEEN 0 AND 3),
    lease_version bigint NOT NULL DEFAULT 0 CHECK (lease_version >= 0),
    lease_owner_id uuid,
    lease_expires_at timestamptz,
    terminal_reason_code text,
    PRIMARY KEY (project_id, id),
    UNIQUE (project_id, run_id, fixture_revision_id, sample_index),
    UNIQUE (project_id, run_id, id),
    UNIQUE (project_id, run_id, run_case_id, id),
    FOREIGN KEY (project_id, run_id, run_case_id, fixture_revision_id)
        REFERENCES run_cases (project_id, run_id, id, fixture_revision_id),
    FOREIGN KEY (project_id, lease_owner_id) REFERENCES execution_agents (project_id, id),
    CHECK ((state = 'RUNNING' AND lease_owner_id IS NOT NULL AND lease_expires_at IS NOT NULL
            AND attempt_count > 0 AND lease_version > 0 AND dispatch_ready_at IS NOT NULL)
        OR (state <> 'RUNNING' AND lease_owner_id IS NULL AND lease_expires_at IS NULL)),
    CHECK ((state = 'RETRY_WAIT') = (next_attempt_at IS NOT NULL)),
    CHECK ((state = 'TERMINAL_ERROR') = (terminal_reason_code IS NOT NULL))
);

CREATE TABLE execution_attempts (
    project_id uuid NOT NULL,
    task_id uuid NOT NULL,
    attempt_number smallint NOT NULL CHECK (attempt_number BETWEEN 1 AND 3),
    lease_version bigint NOT NULL CHECK (lease_version > 0),
    agent_id uuid NOT NULL,
    correlation_id uuid NOT NULL,
    state attempt_state NOT NULL DEFAULT 'RUNNING',
    started_at timestamptz NOT NULL,
    completed_at timestamptz CHECK (completed_at >= started_at),
    duration_ms integer CHECK (duration_ms >= 0),
    reason_code text,
    request_state request_state,
    PRIMARY KEY (project_id, task_id, attempt_number),
    UNIQUE (project_id, task_id, lease_version),
    UNIQUE (project_id, task_id, attempt_number, lease_version, agent_id),
    FOREIGN KEY (project_id, task_id) REFERENCES execution_tasks (project_id, id),
    FOREIGN KEY (project_id, agent_id) REFERENCES execution_agents (project_id, id),
    CHECK ((state <> 'RUNNING') = (completed_at IS NOT NULL)),
    CHECK ((state IN ('EXECUTION_ERROR', 'LEASE_LOST')) = (reason_code IS NOT NULL)),
    CHECK ((state IN ('EXECUTION_ERROR', 'LEASE_LOST')) = (request_state IS NOT NULL))
);

ALTER TABLE execution_tasks ADD CONSTRAINT execution_tasks_lease_attempt_fk
    FOREIGN KEY (project_id, id, attempt_count, lease_version, lease_owner_id)
    REFERENCES execution_attempts (project_id, task_id, attempt_number, lease_version, agent_id)
    DEFERRABLE INITIALLY DEFERRED;

-- Durable observation summary. Its optional evidence payload can expire independently.
CREATE TABLE task_results (
    project_id uuid NOT NULL,
    id uuid NOT NULL,
    run_id uuid NOT NULL,
    run_case_id uuid NOT NULL,
    task_id uuid NOT NULL,
    attempt_number smallint NOT NULL,
    http_status smallint NOT NULL CHECK (http_status BETWEEN 100 AND 599),
    body_state body_state NOT NULL,
    elapsed_ms integer NOT NULL CHECK (elapsed_ms >= 0),
    evidence_complete boolean NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (project_id, id),
    UNIQUE (project_id, task_id),
    UNIQUE (project_id, task_id, attempt_number, id),
    UNIQUE (project_id, run_id, run_case_id, id),
    FOREIGN KEY (project_id, run_id, run_case_id, task_id)
        REFERENCES execution_tasks (project_id, run_id, run_case_id, id),
    FOREIGN KEY (project_id, task_id, attempt_number)
        REFERENCES execution_attempts (project_id, task_id, attempt_number)
);

CREATE TABLE task_observations (
    project_id uuid NOT NULL,
    task_result_id uuid NOT NULL,
    selected_headers jsonb_object NOT NULL,
    normalized_body jsonb,
    effective_schema jsonb CHECK (jsonb_typeof(effective_schema) IN ('object', 'boolean')),
    observed_testbed jsonb_object NOT NULL,
    evidence_issues jsonb NOT NULL DEFAULT '[]' CHECK (jsonb_typeof(evidence_issues) = 'array'),
    PRIMARY KEY (project_id, task_result_id),
    FOREIGN KEY (project_id, task_result_id) REFERENCES task_results (project_id, id)
);

CREATE TABLE attempt_receipts (
    project_id uuid NOT NULL,
    task_id uuid NOT NULL,
    attempt_number smallint NOT NULL,
    lease_version bigint NOT NULL,
    agent_id uuid NOT NULL,
    id uuid NOT NULL UNIQUE,
    idempotency_key text NOT NULL CHECK (idempotency_key ~ '^[A-Za-z0-9._-]{8,128}$'),
    payload_digest digest32 NOT NULL,
    committed_at timestamptz NOT NULL,
    task_state_at_commit task_state NOT NULL CHECK (task_state_at_commit IN ('SUCCEEDED', 'RETRY_WAIT', 'TERMINAL_ERROR')),
    task_result_id uuid,
    PRIMARY KEY (project_id, task_id, attempt_number),
    FOREIGN KEY (project_id, task_id, attempt_number, lease_version, agent_id)
        REFERENCES execution_attempts (project_id, task_id, attempt_number, lease_version, agent_id),
    FOREIGN KEY (project_id, task_id, attempt_number, task_result_id)
        REFERENCES task_results (project_id, task_id, attempt_number, id),
    CHECK ((task_state_at_commit = 'SUCCEEDED') = (task_result_id IS NOT NULL))
);

-- Snapshot rows copy sanitized evidence and have their own lifetime.
-- The source result is retained as metadata even when its observation expires.
CREATE TABLE baseline_observations (
    project_id uuid NOT NULL,
    baseline_id uuid NOT NULL,
    capture_run_id uuid NOT NULL,
    capture_case_id uuid NOT NULL,
    task_result_id uuid NOT NULL,
    selected_headers jsonb_object NOT NULL,
    normalized_body jsonb,
    effective_schema jsonb CHECK (jsonb_typeof(effective_schema) IN ('object', 'boolean')),
    observed_testbed jsonb_object NOT NULL,
    evidence_issues jsonb NOT NULL DEFAULT '[]' CHECK (jsonb_typeof(evidence_issues) = 'array'),
    PRIMARY KEY (project_id, baseline_id, task_result_id),
    UNIQUE (project_id, task_result_id),
    FOREIGN KEY (project_id, baseline_id) REFERENCES baseline_revisions (project_id, id),
    FOREIGN KEY (project_id, capture_run_id, capture_case_id, task_result_id)
        REFERENCES task_results (project_id, run_id, run_case_id, id)
);

CREATE TABLE findings (
    project_id uuid NOT NULL,
    id uuid NOT NULL,
    run_id uuid NOT NULL,
    run_case_id uuid NOT NULL,
    task_result_id uuid,
    rule_id text NOT NULL CHECK (btrim(rule_id) <> ''),
    severity finding_severity NOT NULL,
    pointer text NOT NULL CHECK (pointer = '' OR pointer LIKE '/%'),
    reason_code text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (project_id, id),
    UNIQUE (project_id, run_case_id, id),
    FOREIGN KEY (project_id, run_id, run_case_id) REFERENCES run_cases (project_id, run_id, id),
    FOREIGN KEY (project_id, run_id, run_case_id, task_result_id)
        REFERENCES task_results (project_id, run_id, run_case_id, id)
);

CREATE TABLE finding_payloads (
    project_id uuid NOT NULL,
    finding_id uuid NOT NULL,
    expected jsonb,
    actual jsonb,
    PRIMARY KEY (project_id, finding_id),
    FOREIGN KEY (project_id, finding_id) REFERENCES findings (project_id, id),
    CHECK (num_nonnulls(expected, actual) > 0)
);

CREATE TABLE review_decisions (
    project_id uuid NOT NULL REFERENCES projects (id),
    id uuid NOT NULL,
    baseline_id uuid,
    run_case_id uuid,
    finding_id uuid,
    reviewer_subject text NOT NULL,
    disposition review_disposition NOT NULL,
    rationale text NOT NULL CHECK (btrim(rationale) <> ''),
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (project_id, id),
    FOREIGN KEY (project_id, baseline_id) REFERENCES baseline_revisions (project_id, id),
    FOREIGN KEY (project_id, run_case_id) REFERENCES run_cases (project_id, id),
    FOREIGN KEY (project_id, run_case_id, finding_id) REFERENCES findings (project_id, run_case_id, id),
    CHECK (num_nonnulls(baseline_id, run_case_id) = 1),
    CHECK (finding_id IS NULL OR run_case_id IS NOT NULL)
);

CREATE TABLE import_previews (
    project_id uuid NOT NULL REFERENCES projects (id),
    id uuid NOT NULL,
    owner_subject text NOT NULL,
    project_version bigint NOT NULL CHECK (project_version > 0),
    created_at timestamptz NOT NULL DEFAULT now(),
    expires_at timestamptz NOT NULL CHECK (expires_at > created_at),
    consumed_at timestamptz CHECK (consumed_at >= created_at AND consumed_at < expires_at),
    normalized_rows jsonb NOT NULL CHECK (jsonb_typeof(normalized_rows) = 'array'),
    PRIMARY KEY (project_id, id)
);

CREATE TABLE api_idempotency_receipts (
    project_id uuid NOT NULL REFERENCES projects (id),
    principal_kind actor_kind NOT NULL,
    principal_key text NOT NULL,
    -- Stable operation plus canonical addressed resource ID, if the route has one.
    operation_scope text NOT NULL,
    idempotency_key text NOT NULL CHECK (idempotency_key ~ '^[A-Za-z0-9._-]{8,128}$'),
    request_digest digest32 NOT NULL,
    http_status smallint NOT NULL CHECK (http_status BETWEEN 200 AND 299),
    response_identifiers jsonb_object NOT NULL,
    response_etag text,
    response_location text,
    run_id uuid,
    created_at timestamptz NOT NULL DEFAULT now(),
    expires_at timestamptz CHECK (expires_at > created_at),
    PRIMARY KEY (project_id, principal_kind, principal_key, operation_scope, idempotency_key),
    FOREIGN KEY (project_id, run_id) REFERENCES runs (project_id, id),
    CHECK (run_id IS NULL OR expires_at IS NULL)
);

CREATE TABLE credential_audit_events (
    project_id uuid NOT NULL REFERENCES projects (id),
    id uuid NOT NULL,
    actor_type text NOT NULL CHECK (actor_type IN ('MEMBER', 'CI', 'AGENT', 'ENROLLMENT')),
    actor_key text NOT NULL,
    event_type text NOT NULL,
    subject_id uuid NOT NULL,
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    metadata jsonb_object NOT NULL DEFAULT '{}',
    PRIMARY KEY (project_id, id)
);

-- P1 evidence metadata remains linkable after its content expires.
CREATE TABLE run_evidence_uploads (
    project_id uuid NOT NULL REFERENCES projects (id),
    id uuid NOT NULL,
    commit_sha git_sha NOT NULL,
    owner_kind actor_kind NOT NULL,
    owner_key text NOT NULL,
    source text NOT NULL CHECK (source IN ('LOG', 'DIFF')),
    created_at timestamptz NOT NULL DEFAULT now(),
    expires_at timestamptz NOT NULL CHECK (expires_at > created_at),
    sanitized_excerpt text CHECK (char_length(sanitized_excerpt) BETWEEN 1 AND 16384),
    PRIMARY KEY (project_id, id),
    UNIQUE (id),
    UNIQUE (id),
    UNIQUE (project_id, id, commit_sha)
);

CREATE TABLE run_evidence_links (
    project_id uuid NOT NULL,
    run_id uuid NOT NULL,
    evidence_id uuid NOT NULL,
    commit_sha git_sha NOT NULL,
    PRIMARY KEY (project_id, run_id, evidence_id),
    FOREIGN KEY (project_id, run_id, commit_sha) REFERENCES runs (project_id, id, commit_sha),
    FOREIGN KEY (project_id, evidence_id, commit_sha) REFERENCES run_evidence_uploads (project_id, id, commit_sha)
);

CREATE TABLE evidence_items (
    project_id uuid NOT NULL,
    id uuid NOT NULL,
    run_id uuid NOT NULL,
    run_case_id uuid NOT NULL,
    source text NOT NULL CHECK (source IN ('FINDING', 'LOG', 'DIFF', 'OBSERVATION')),
    finding_id uuid,
    upload_id uuid,
    sanitized_excerpt jsonb,
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (project_id, id),
    UNIQUE (project_id, run_case_id, id),
    FOREIGN KEY (project_id, run_id, run_case_id) REFERENCES run_cases (project_id, run_id, id),
    FOREIGN KEY (project_id, run_case_id, finding_id) REFERENCES findings (project_id, run_case_id, id),
    FOREIGN KEY (project_id, run_id, upload_id) REFERENCES run_evidence_links (project_id, run_id, evidence_id),
    CHECK (num_nonnulls(finding_id, upload_id) <= 1),
    CHECK ((source = 'FINDING') = (finding_id IS NOT NULL)),
    CHECK (upload_id IS NULL OR source IN ('LOG', 'DIFF'))
);

CREATE TABLE diagnoses (
    project_id uuid NOT NULL,
    id uuid NOT NULL,
    run_id uuid NOT NULL,
    run_case_id uuid NOT NULL,
    request_number integer NOT NULL CHECK (request_number > 0),
    state diagnosis_state NOT NULL DEFAULT 'QUEUED',
    reason_code text,
    model_metadata jsonb_object,
    created_at timestamptz NOT NULL DEFAULT now(),
    completed_at timestamptz CHECK (completed_at >= created_at),
    PRIMARY KEY (project_id, id),
    UNIQUE (project_id, run_id, id),
    UNIQUE (project_id, run_case_id, id),
    UNIQUE (project_id, run_case_id, request_number),
    FOREIGN KEY (project_id, run_id, run_case_id) REFERENCES run_cases (project_id, run_id, id),
    CHECK ((state IN ('COMPLETED', 'INSUFFICIENT_EVIDENCE', 'ERROR')) = (completed_at IS NOT NULL))
);

CREATE UNIQUE INDEX diagnoses_one_active_per_case
    ON diagnoses (project_id, run_case_id) WHERE completed_at IS NULL;

CREATE TABLE diagnosis_outputs (
    project_id uuid NOT NULL,
    diagnosis_id uuid NOT NULL,
    content jsonb_object NOT NULL,
    PRIMARY KEY (project_id, diagnosis_id),
    FOREIGN KEY (project_id, diagnosis_id) REFERENCES diagnoses (project_id, id)
);

CREATE TABLE diagnosis_evidence (
    project_id uuid NOT NULL,
    run_case_id uuid NOT NULL,
    diagnosis_id uuid NOT NULL,
    evidence_id uuid NOT NULL,
    PRIMARY KEY (project_id, diagnosis_id, evidence_id),
    FOREIGN KEY (project_id, run_case_id, diagnosis_id) REFERENCES diagnoses (project_id, run_case_id, id),
    FOREIGN KEY (project_id, run_case_id, evidence_id) REFERENCES evidence_items (project_id, run_case_id, id)
);

-- Kafka messages are assembled from identifiers. There is no free-form message payload.
CREATE TABLE outbox_events (
    project_id uuid NOT NULL,
    id uuid NOT NULL UNIQUE,
    run_id uuid NOT NULL,
    kind outbox_kind NOT NULL,
    task_id uuid,
    diagnosis_id uuid,
    created_at timestamptz NOT NULL DEFAULT now(),
    next_publish_at timestamptz NOT NULL DEFAULT now(),
    publish_attempt_count integer NOT NULL DEFAULT 0 CHECK (publish_attempt_count >= 0),
    publisher_claim_id uuid,
    publisher_claim_expires_at timestamptz,
    published_at timestamptz CHECK (published_at >= created_at),
    PRIMARY KEY (project_id, id),
    FOREIGN KEY (project_id, run_id) REFERENCES runs (project_id, id),
    FOREIGN KEY (project_id, run_id, task_id) REFERENCES execution_tasks (project_id, run_id, id),
    FOREIGN KEY (project_id, run_id, diagnosis_id) REFERENCES diagnoses (project_id, run_id, id),
    CHECK ((kind = 'DIAGNOSIS_REQUESTED' AND diagnosis_id IS NOT NULL AND task_id IS NULL)
        OR (kind <> 'DIAGNOSIS_REQUESTED' AND task_id IS NOT NULL AND diagnosis_id IS NULL)),
    CHECK ((publisher_claim_id IS NULL) = (publisher_claim_expires_at IS NULL)),
    CHECK (published_at IS NULL OR publisher_claim_id IS NULL)
);

CREATE UNIQUE INDEX outbox_one_event_per_task_kind
    ON outbox_events (project_id, task_id, kind) WHERE task_id IS NOT NULL;
CREATE UNIQUE INDEX outbox_one_event_per_diagnosis
    ON outbox_events (project_id, diagnosis_id) WHERE diagnosis_id IS NOT NULL;

CREATE INDEX projects_history_idx ON projects (created_at DESC, id DESC);
CREATE INDEX environments_history_idx ON environments (project_id, created_at DESC, id DESC);
CREATE INDEX test_cases_history_idx ON test_cases (project_id, created_at DESC, id DESC);
CREATE INDEX baselines_history_idx ON baseline_revisions (project_id, created_at DESC, id DESC);
CREATE INDEX baselines_current_idx
    ON baseline_revisions (project_id, approved_at DESC, id DESC) WHERE state = 'APPROVED';
CREATE INDEX runs_history_idx ON runs (project_id, created_at DESC, id DESC);
CREATE INDEX runs_workspace_history_idx ON runs (created_at DESC, id DESC);
CREATE INDEX runs_verdict_idx ON runs (project_id, verdict, created_at DESC, id DESC) WHERE verdict IS NOT NULL;
CREATE INDEX runs_commit_idx ON runs (project_id, commit_sha, created_at DESC, id DESC);
CREATE INDEX runs_baseline_idx ON runs (project_id, baseline_id, created_at DESC, id DESC);
CREATE INDEX runs_active_deadline_idx ON runs (deadline_at, project_id, id) WHERE completed_at IS NULL;
CREATE INDEX run_evidence_retention_due_idx
    ON run_evidence_retention (purge_after, project_id, run_id) WHERE purged_at IS NULL;
CREATE INDEX run_cases_history_idx ON run_cases (project_id, run_id, created_at DESC, id DESC);
CREATE INDEX tasks_ready_idx
    ON execution_tasks (project_id, run_id, dispatch_ready_at, id) WHERE state = 'PENDING' AND dispatch_ready_at IS NOT NULL;
CREATE INDEX tasks_retry_due_idx
    ON execution_tasks (next_attempt_at, project_id, id) WHERE state = 'RETRY_WAIT';
CREATE INDEX tasks_expired_lease_idx
    ON execution_tasks (lease_expires_at, project_id, id) WHERE state = 'RUNNING';
CREATE INDEX tasks_agent_leases_idx
    ON execution_tasks (project_id, lease_owner_id) WHERE state = 'RUNNING';
CREATE INDEX attempts_agent_idx ON execution_attempts (project_id, agent_id, started_at DESC);
CREATE INDEX bindings_environment_idx ON agent_environment_bindings (project_id, environment_id, agent_id);
CREATE INDEX findings_severity_idx ON findings (project_id, run_id, severity, run_case_id);
CREATE INDEX reviews_baseline_history_idx
    ON review_decisions (project_id, baseline_id, created_at DESC, id DESC) WHERE baseline_id IS NOT NULL;
CREATE INDEX reviews_case_history_idx
    ON review_decisions (project_id, run_case_id, created_at DESC, id DESC) WHERE run_case_id IS NOT NULL;
CREATE INDEX import_previews_expiry_idx ON import_previews (expires_at);
CREATE INDEX idempotency_expiry_idx ON api_idempotency_receipts (expires_at) WHERE expires_at IS NOT NULL;
CREATE INDEX run_evidence_expiry_idx ON run_evidence_uploads (expires_at) WHERE sanitized_excerpt IS NOT NULL;
CREATE INDEX outbox_pending_idx ON outbox_events (next_publish_at, id) WHERE published_at IS NULL;

CREATE FUNCTION reject_mutation() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% is append-only', TG_TABLE_NAME USING ERRCODE = '23514';
END;
$$;

CREATE TRIGGER redaction_revisions_append_only BEFORE UPDATE OR DELETE ON redaction_policy_revisions
    FOR EACH ROW EXECUTE FUNCTION reject_mutation();
CREATE TRIGGER environment_revisions_append_only BEFORE UPDATE OR DELETE ON environment_revisions
    FOR EACH ROW EXECUTE FUNCTION reject_mutation();
CREATE TRIGGER fixture_revisions_append_only BEFORE UPDATE OR DELETE ON test_case_revisions
    FOR EACH ROW EXECUTE FUNCTION reject_mutation();
CREATE TRIGGER task_results_append_only BEFORE UPDATE OR DELETE ON task_results
    FOR EACH ROW EXECUTE FUNCTION reject_mutation();
CREATE TRIGGER attempt_receipts_append_only BEFORE UPDATE OR DELETE ON attempt_receipts
    FOR EACH ROW EXECUTE FUNCTION reject_mutation();
CREATE TRIGGER review_decisions_append_only BEFORE UPDATE OR DELETE ON review_decisions
    FOR EACH ROW EXECUTE FUNCTION reject_mutation();
CREATE TRIGGER credential_events_append_only BEFORE UPDATE OR DELETE ON credential_audit_events
    FOR EACH ROW EXECUTE FUNCTION reject_mutation();

CREATE FUNCTION protect_baseline() RETURNS trigger
    LANGUAGE plpgsql SET search_path = pg_catalog, invariant AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'baseline history cannot be deleted' USING ERRCODE = '23514';
    END IF;
    IF TG_OP = 'INSERT' THEN
        IF NEW.state <> 'DRAFT' THEN
            RAISE EXCEPTION 'a baseline starts as a draft' USING ERRCODE = '23514';
        END IF;
        RETURN NEW;
    END IF;
    IF NEW.row_version <> OLD.row_version + 1 THEN
        RAISE EXCEPTION 'baseline version must advance' USING ERRCODE = '23514';
    END IF;
    IF OLD.state = 'DRAFT' AND NEW.state IN ('DRAFT', 'APPROVED')
        AND ROW(NEW.project_id, NEW.id, NEW.created_at, NEW.previous_baseline_id)
            IS NOT DISTINCT FROM ROW(OLD.project_id, OLD.id, OLD.created_at, OLD.previous_baseline_id) THEN
        IF NEW.state = 'APPROVED' AND NOT EXISTS (
            SELECT 1 FROM runs r
            WHERE r.project_id = NEW.project_id AND r.baseline_id = NEW.id
                AND r.mode = 'CAPTURE' AND r.status = 'COMPLETED'
                AND EXISTS (
                    SELECT 1 FROM run_cases c JOIN test_case_revisions f
                        ON (f.project_id, f.id) = (c.project_id, c.fixture_revision_id)
                    WHERE (c.project_id, c.run_id) = (r.project_id, r.id) AND f.is_mandatory
                )
                AND NOT EXISTS (
                    SELECT 1 FROM run_cases c JOIN test_case_revisions f
                        ON (f.project_id, f.id) = (c.project_id, c.fixture_revision_id)
                    WHERE (c.project_id, c.run_id) = (r.project_id, r.id) AND f.is_mandatory
                        AND (
                            NOT EXISTS (
                                SELECT 1 FROM execution_tasks t
                                WHERE (t.project_id, t.run_case_id) = (c.project_id, c.id)
                                    AND t.sample_phase <> 'WARM_UP'
                            )
                            OR EXISTS (
                                SELECT 1 FROM execution_tasks t
                                LEFT JOIN task_results tr ON (tr.project_id, tr.task_id) = (t.project_id, t.id)
                                LEFT JOIN baseline_observations bo ON (bo.project_id, bo.baseline_id, bo.task_result_id)
                                    = (tr.project_id, NEW.id, tr.id)
                                WHERE (t.project_id, t.run_case_id) = (c.project_id, c.id)
                                    AND (t.state <> 'SUCCEEDED' OR (
                                        t.sample_phase <> 'WARM_UP'
                                        AND (tr.evidence_complete IS DISTINCT FROM true OR bo.task_result_id IS NULL)
                                    ))
                            )
                        )
                )
        ) THEN
            RAISE EXCEPTION 'baseline requires complete mandatory capture evidence' USING ERRCODE = '23514';
        END IF;
        RETURN NEW;
    END IF;
    IF OLD.state = 'APPROVED' AND NEW.state = 'RETIRED'
        AND (to_jsonb(NEW) - ARRAY['state', 'retired_at', 'row_version'])
            = (to_jsonb(OLD) - ARRAY['state', 'retired_at', 'row_version']) THEN
        RETURN NEW;
    END IF;
    RAISE EXCEPTION 'invalid baseline transition or frozen baseline metadata change' USING ERRCODE = '23514';
END;
$$;

CREATE TRIGGER baseline_metadata_guard BEFORE INSERT OR UPDATE OR DELETE ON baseline_revisions
    FOR EACH ROW EXECUTE FUNCTION protect_baseline();

CREATE FUNCTION protect_baseline_observation() RETURNS trigger
    LANGUAGE plpgsql SET search_path = pg_catalog, invariant AS $$
DECLARE
    current_state approval_state;
BEGIN
    IF TG_OP = 'INSERT' THEN
        SELECT b.state INTO current_state
        FROM baseline_revisions b WHERE b.project_id = NEW.project_id AND b.id = NEW.baseline_id
        FOR UPDATE;
        IF current_state = 'DRAFT' AND EXISTS (
            SELECT 1 FROM runs r
            WHERE r.project_id = NEW.project_id AND r.id = NEW.capture_run_id
                AND r.baseline_id = NEW.baseline_id AND r.mode = 'CAPTURE'
        ) THEN
            RETURN NEW;
        END IF;
    ELSIF TG_OP = 'DELETE' THEN
        SELECT b.state INTO current_state
        FROM baseline_revisions b WHERE b.project_id = OLD.project_id AND b.id = OLD.baseline_id
        FOR UPDATE;
        IF current_state = 'RETIRED' THEN
            RETURN OLD;
        END IF;
    END IF;
    RAISE EXCEPTION 'baseline observation is frozen or has the wrong capture source' USING ERRCODE = '23514';
END;
$$;

CREATE TRIGGER baseline_observation_guard BEFORE INSERT OR UPDATE OR DELETE ON baseline_observations
    FOR EACH ROW EXECUTE FUNCTION protect_baseline_observation();

CREATE FUNCTION protect_run() RETURNS trigger
    LANGUAGE plpgsql SET search_path = pg_catalog, invariant AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'run history cannot be deleted' USING ERRCODE = '23514';
    END IF;
    IF TG_OP = 'INSERT' THEN
        IF NEW.status <> 'QUEUED' THEN
            RAISE EXCEPTION 'a run starts queued' USING ERRCODE = '23514';
        END IF;
        IF NOT EXISTS (
            SELECT 1 FROM baseline_revisions b
            JOIN environments e ON e.project_id = b.project_id AND e.id = NEW.environment_id
            JOIN environment_revisions er
                ON (er.project_id, er.environment_id, er.revision_no) = (e.project_id, e.id, NEW.environment_revision_no)
            WHERE (b.project_id, b.id) = (NEW.project_id, NEW.baseline_id) AND e.retired_at IS NULL
                AND (
                    (NEW.mode = 'CAPTURE' AND b.state = 'DRAFT' AND er.role = 'KNOWN_GOOD')
                    OR
                    (NEW.mode = 'REPLAY' AND b.state = 'APPROVED' AND er.role = 'CANDIDATE' AND EXISTS (
                        SELECT 1 FROM runs capture
                        WHERE (capture.project_id, capture.baseline_id) = (b.project_id, b.id)
                            AND capture.mode = 'CAPTURE'
                            AND capture.redaction_revision_id = NEW.redaction_revision_id
                            AND capture.comparison_engine_version = NEW.comparison_engine_version
                    ))
                )
        ) THEN
            RAISE EXCEPTION 'run references an ineligible baseline, environment or policy' USING ERRCODE = '23514';
        END IF;
        RETURN NEW;
    END IF;
    IF OLD.completed_at IS NOT NULL OR
        (to_jsonb(NEW) - ARRAY['status', 'verdict', 'reason_code', 'completed_at'])
            <> (to_jsonb(OLD) - ARRAY['status', 'verdict', 'reason_code', 'completed_at']) OR
        (OLD.status = 'RUNNING' AND NEW.status = 'QUEUED') THEN
        RAISE EXCEPTION 'run plan or terminal outcome is frozen' USING ERRCODE = '23514';
    END IF;
    IF NEW.completed_at IS NOT NULL AND EXISTS (
        SELECT 1 FROM execution_tasks t
        WHERE (t.project_id, t.run_id) = (NEW.project_id, NEW.id)
            AND t.state NOT IN ('SUCCEEDED', 'TERMINAL_ERROR')
    ) THEN
        RAISE EXCEPTION 'a run cannot finish with unsettled tasks' USING ERRCODE = '23514';
    END IF;
    IF NEW.verdict = 'PASS' AND (
        NEW.status <> 'COMPLETED'
        OR EXISTS (
            SELECT 1 FROM findings f
            WHERE (f.project_id, f.run_id) = (NEW.project_id, NEW.id) AND f.severity = 'BREAKING'
        )
        OR NOT EXISTS (
            SELECT 1 FROM run_cases c JOIN test_case_revisions f
                ON (f.project_id, f.id) = (c.project_id, c.fixture_revision_id)
            WHERE (c.project_id, c.run_id) = (NEW.project_id, NEW.id) AND f.is_mandatory
        )
        OR EXISTS (
            SELECT 1 FROM run_cases c JOIN test_case_revisions f
                ON (f.project_id, f.id) = (c.project_id, c.fixture_revision_id)
            WHERE (c.project_id, c.run_id) = (NEW.project_id, NEW.id) AND f.is_mandatory
                AND (
                    c.case_verdict IS DISTINCT FROM 'PASS'
                    OR NOT EXISTS (
                        SELECT 1 FROM execution_tasks t
                        WHERE (t.project_id, t.run_case_id) = (c.project_id, c.id) AND t.sample_phase <> 'WARM_UP'
                    )
                    OR EXISTS (
                        SELECT 1 FROM execution_tasks t
                        LEFT JOIN task_results tr ON (tr.project_id, tr.task_id) = (t.project_id, t.id)
                        WHERE (t.project_id, t.run_case_id) = (c.project_id, c.id)
                            AND (t.state <> 'SUCCEEDED'
                                OR (t.sample_phase <> 'WARM_UP' AND tr.evidence_complete IS DISTINCT FROM true))
                    )
                )
        )
    ) THEN
        RAISE EXCEPTION 'run lacks a complete nonblocking comparison' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER run_plan_guard BEFORE INSERT OR UPDATE OR DELETE ON runs
    FOR EACH ROW EXECUTE FUNCTION protect_run();

CREATE FUNCTION protect_run_children() RETURNS trigger
    LANGUAGE plpgsql SET search_path = pg_catalog, invariant AS $$
DECLARE
    current_status run_state;
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION '% history cannot be deleted', TG_TABLE_NAME USING ERRCODE = '23514';
    END IF;
    SELECT r.status INTO current_status
    FROM runs r WHERE (r.project_id, r.id) = (NEW.project_id, NEW.run_id);
    IF current_status IN ('COMPLETED', 'ERROR')
        OR (TG_OP = 'INSERT' AND TG_TABLE_NAME IN ('run_cases', 'execution_tasks') AND current_status <> 'QUEUED') THEN
        RAISE EXCEPTION 'run plan or outcome is frozen' USING ERRCODE = '23514';
    END IF;
    IF TG_OP = 'UPDATE' AND (to_jsonb(NEW) - TG_ARGV) <> (to_jsonb(OLD) - TG_ARGV) THEN
        RAISE EXCEPTION 'cannot change pinned data in %', TG_TABLE_NAME USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER run_cases_plan_guard BEFORE INSERT OR UPDATE OR DELETE ON run_cases
    FOR EACH ROW EXECUTE FUNCTION protect_run_children('case_verdict', 'latency_summary');
CREATE TRIGGER execution_tasks_plan_guard BEFORE INSERT OR UPDATE OR DELETE ON execution_tasks
    FOR EACH ROW EXECUTE FUNCTION protect_run_children(
        'state', 'dispatch_ready_at', 'next_attempt_at', 'attempt_count', 'lease_version',
        'lease_owner_id', 'lease_expires_at', 'terminal_reason_code'
    );
CREATE TRIGGER findings_history_guard BEFORE INSERT OR UPDATE OR DELETE ON findings
    FOR EACH ROW EXECUTE FUNCTION protect_run_children();

COMMIT;
