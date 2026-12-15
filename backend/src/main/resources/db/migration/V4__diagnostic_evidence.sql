ALTER TABLE invariant.run_evidence_uploads ADD COLUMN test_case_id uuid;
ALTER TABLE invariant.run_evidence_uploads
    ADD FOREIGN KEY (project_id, test_case_id) REFERENCES invariant.test_cases (project_id, id);
ALTER TABLE invariant.diagnoses ADD COLUMN started_at timestamptz;
CREATE INDEX diagnoses_queue_idx ON invariant.diagnoses (created_at, id) WHERE completed_at IS NULL;
