CREATE TABLE invariant.agent_claim_windows (
    project_id uuid NOT NULL,
    agent_id uuid NOT NULL,
    window_start bigint NOT NULL CHECK (window_start >= 0),
    polls integer NOT NULL CHECK (polls > 0),
    PRIMARY KEY (project_id, agent_id),
    FOREIGN KEY (project_id, agent_id) REFERENCES invariant.execution_agents (project_id, id)
);
