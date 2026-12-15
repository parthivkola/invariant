-- Separate approval and deterministic PASS from advisory sample failures.

CREATE OR REPLACE FUNCTION invariant.protect_baseline() RETURNS trigger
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
                                    AND t.sample_phase = 'FUNCTIONAL'
                            )
                            OR EXISTS (
                                SELECT 1 FROM execution_tasks t
                                LEFT JOIN task_results tr ON (tr.project_id, tr.task_id) = (t.project_id, t.id)
                                LEFT JOIN baseline_observations bo ON (bo.project_id, bo.baseline_id, bo.task_result_id)
                                    = (tr.project_id, NEW.id, tr.id)
                                WHERE (t.project_id, t.run_case_id) = (c.project_id, c.id)
                                    AND t.sample_phase = 'FUNCTIONAL'
                                    AND (t.state <> 'SUCCEEDED' OR tr.evidence_complete IS DISTINCT FROM true
                                        OR bo.task_result_id IS NULL)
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

CREATE OR REPLACE FUNCTION invariant.protect_run() RETURNS trigger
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
                        WHERE (t.project_id, t.run_case_id) = (c.project_id, c.id) AND t.sample_phase = 'FUNCTIONAL'
                    )
                    OR EXISTS (
                        SELECT 1 FROM execution_tasks t
                        LEFT JOIN task_results tr ON (tr.project_id, tr.task_id) = (t.project_id, t.id)
                        WHERE (t.project_id, t.run_case_id) = (c.project_id, c.id)
                            AND t.sample_phase = 'FUNCTIONAL'
                            AND (t.state <> 'SUCCEEDED' OR tr.evidence_complete IS DISTINCT FROM true)
                    )
                )
        )
    ) THEN
        RAISE EXCEPTION 'run lacks a complete nonblocking comparison' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;
