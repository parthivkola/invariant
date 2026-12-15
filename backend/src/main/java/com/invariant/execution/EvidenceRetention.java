package com.invariant.execution;

import java.util.UUID;

import com.invariant.project.ProjectService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
@ConditionalOnProperty(name="invariant.retention.enabled", havingValue="true")
class EvidenceRetention {
    private record DueRun(UUID project, UUID run) {}

    private final JdbcClient jdbc;
    private final ProjectService projects;
    private final TransactionTemplate transactions;

    EvidenceRetention(JdbcClient jdbc, ProjectService projects, TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.projects = projects;
        this.transactions = transactions;
    }

    @Scheduled(fixedDelayString="${invariant.retention.delay-ms:60000}", scheduler="diagnosisScheduler")
    void sweep() {
        var runs = jdbc.sql("""
                SELECT project_id,run_id FROM invariant.run_evidence_retention
                WHERE purged_at IS NULL AND purge_after <= clock_timestamp()
                ORDER BY purge_after,project_id,run_id LIMIT 8
                """).query((rs, index) -> new DueRun(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class))).list();
        for (var run : runs) {
            transactions.executeWithoutResult(transaction -> purge(run));
        }
        jdbc.sql("""
                WITH batch AS (
                    SELECT project_id,id FROM invariant.run_evidence_uploads
                    WHERE sanitized_excerpt IS NOT NULL AND expires_at <= clock_timestamp()
                    ORDER BY expires_at,project_id,id LIMIT 250 FOR UPDATE SKIP LOCKED
                )
                UPDATE invariant.run_evidence_uploads u SET sanitized_excerpt=NULL
                FROM batch WHERE (u.project_id,u.id)=(batch.project_id,batch.id)
                """).update();
        // Preserve recently expired previews for their stable conflict response. Receipts are independent.
        jdbc.sql("""
                WITH batch AS (
                    SELECT project_id,id FROM invariant.import_previews
                    WHERE expires_at <= clock_timestamp()-interval '1 day'
                    ORDER BY expires_at,project_id,id LIMIT 250 FOR UPDATE SKIP LOCKED
                )
                DELETE FROM invariant.import_previews p USING batch
                WHERE (p.project_id,p.id)=(batch.project_id,batch.id)
                """).update();
    }

    private void purge(DueRun run) {
        // Capture approval and diagnosis completion use the same project lock.
        projects.lock(run.project());
        if (execute("""
                UPDATE invariant.run_evidence_retention SET purged_at=clock_timestamp()
                WHERE project_id=:project AND run_id=:run AND purged_at IS NULL
                  AND purge_after <= clock_timestamp()
                """, run) == 0) return;

        execute("""
                DELETE FROM invariant.task_observations o USING invariant.task_results r
                WHERE (o.project_id,o.task_result_id)=(r.project_id,r.id)
                  AND r.project_id=:project AND r.run_id=:run
                """, run);
        execute("""
                DELETE FROM invariant.finding_payloads p USING invariant.findings f
                WHERE (p.project_id,p.finding_id)=(f.project_id,f.id)
                  AND f.project_id=:project AND f.run_id=:run
                """, run);
        execute("""
                DELETE FROM invariant.diagnosis_outputs o USING invariant.diagnoses d
                WHERE (o.project_id,o.diagnosis_id)=(d.project_id,d.id)
                  AND d.project_id=:project AND d.run_id=:run
                """, run);
        execute("""
                UPDATE invariant.evidence_items SET sanitized_excerpt=NULL
                WHERE project_id=:project AND run_id=:run AND sanitized_excerpt IS NOT NULL
                """, run);
        // Approved snapshots, attempt receipts and stable evidence IDs remain in their own tables.
    }

    private int execute(String sql, DueRun run) {
        return jdbc.sql(sql).param("project", run.project()).param("run", run.run()).update();
    }
}
