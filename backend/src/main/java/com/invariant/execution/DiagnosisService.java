package com.invariant.execution;

import static com.invariant.execution.ExecutionStore.*;

import java.util.UUID;

import com.invariant.api.ApiError;
import com.invariant.project.ProjectService;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

@Service
@EnableScheduling
class DiagnosisService {
    private final ExecutionStore store;
    private final ProjectService projects;
    private final DiagnosticEvidence evidence;
    private final DiagnosisProviderSettingsService providerSettings;
    private final DiagnosisProvider provider;
    private final TransactionTemplate transactions;

    DiagnosisService(ExecutionStore store, ProjectService projects, DiagnosticEvidence evidence,
                     DiagnosisProviderSettingsService providerSettings, DiagnosisProvider provider,
                     TransactionTemplate transactions) {
        this.store = store;
        this.projects = projects;
        this.evidence = evidence;
        this.providerSettings = providerSettings;
        this.provider = provider;
        this.transactions = transactions;
    }

    @Bean
    static ThreadPoolTaskScheduler diagnosisScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setThreadNamePrefix("diagnosis-");
        scheduler.setRemoveOnCancelPolicy(true);
        return scheduler;
    }

    private record Subject(UUID project, UUID run, String verdict, boolean enabled, boolean expired, boolean terminal) {}
    private record Job(UUID project, UUID id, UUID result) {}

    private Subject subject(UUID result) {
        return store.jdbc.sql("""
                SELECT c.project_id,c.run_id,c.case_verdict,p.diagnosis_enabled,r.completed_at IS NOT NULL AS terminal,
                    e.purged_at IS NOT NULL OR e.purge_after<=clock_timestamp() AS expired
                FROM invariant.run_cases c JOIN invariant.runs r ON (c.project_id,c.run_id)=(r.project_id,r.id)
                JOIN invariant.projects p ON p.id=c.project_id
                LEFT JOIN invariant.run_evidence_retention e ON (e.project_id,e.run_id)=(r.project_id,r.id)
                WHERE c.id=:id AND r.mode='REPLAY'
                """).param("id",result).query((row,n) -> new Subject(uuid(row,"project_id"),uuid(row,"run_id"),
                row.getString("case_verdict"),row.getBoolean("diagnosis_enabled"),row.getBoolean("expired"),row.getBoolean("terminal")))
                .optional().orElseThrow(ApiError::notFound);
    }

    JsonNode read(UUID result) {
        Subject subject = subject(result);
        return read(result,subject,null);
    }

    private JsonNode read(UUID result, Subject subject, UUID requested) {
        var view = JSON.createObjectNode().put("resultId",result.toString());
        if (!subject.enabled()) {
            return view.put("status","DISABLED");
        }
        if (subject.expired()) {
            return view.put("status","INSUFFICIENT_EVIDENCE").put("reasonCode","EVIDENCE_EXPIRED");
        }
        return store.jdbc.sql("""
                SELECT d.state,d.reason_code,d.model_metadata,o.content
                FROM invariant.diagnoses d LEFT JOIN invariant.diagnosis_outputs o
                  ON (d.project_id,d.id)=(o.project_id,o.diagnosis_id)
                WHERE d.project_id=:project AND d.run_case_id=:result
                    AND (CAST(:requested AS uuid) IS NULL OR d.id=:requested)
                ORDER BY d.request_number DESC LIMIT 1
                """).param("project",subject.project()).param("result",result).param("requested",requested)
                .query((row,n) -> {
                    view.put("status",row.getString("state"));
                    if (row.getString("reason_code") != null) {
                        view.put("reasonCode",row.getString("reason_code"));
                    }
                    JsonNode content = json(row,"content");
                    if (content != null) {
                        view.set("output",content);
                    }
                    JsonNode metrics = json(row,"model_metadata");
                    if (metrics != null) {
                        view.set("modelMetadata",metrics);
                    }
                    return (JsonNode) view;
                }).optional().orElseGet(() -> view.put("status","NOT_REQUESTED"));
    }

    @Transactional
    public JsonNode request(UUID result, String member, String key) {
        Subject subject = subject(result);
        projects.lock(subject.project());
        subject = subject(result);
        var input = JSON.createObjectNode().put("resultId",result.toString());
        Receipt receipt = store.receipt(subject.project(),member,"diagnose",key,input);
        if (receipt != null) {
            return read(result,subject,inputId(receipt.body(),"diagnosisId"));
        }
        if (!subject.enabled() || !subject.terminal() || !("FAIL".equals(subject.verdict()) || "ERROR".equals(subject.verdict()))) {
            throw conflict("DIAGNOSIS_UNAVAILABLE","Enable diagnosis and select a failed replay case.");
        }
        evidence.registerFindings(subject.project(),result);
        UUID id = store.jdbc.sql("""
                SELECT id FROM invariant.diagnoses WHERE project_id=:project AND run_case_id=:id
                  AND completed_at IS NULL
                """).param("project",subject.project()).param("id",result).query(UUID.class).optional().orElse(null);
        if (id == null) {
            int pending = store.jdbc.sql("""
                    SELECT count(*) FROM invariant.diagnoses WHERE project_id=:project AND completed_at IS NULL
                    """).param("project",subject.project()).query(Integer.class).single();
            if (pending >= 16) {
                throw ApiError.rateLimited(5);
            }
            id = UUID.randomUUID();
            store.jdbc.sql("""
                    INSERT INTO invariant.diagnoses (project_id,id,run_id,run_case_id,request_number)
                    SELECT :project,:id,:run,:result,1+COALESCE(max(request_number),0)
                    FROM invariant.diagnoses WHERE project_id=:project AND run_case_id=:result
                    """).param("project",subject.project()).param("run",subject.run()).param("result",result)
                    .param("id",id).update();
        }
        store.save(subject.project(),member,"diagnose",key,input,202,
                JSON.createObjectNode().put("diagnosisId",id.toString()),null,subject.run());
        return read(result,subject,id);
    }

    @Scheduled(fixedDelay=500, scheduler="diagnosisScheduler")
    public void process() {
        // This PostgreSQL-backed queue stays independent of the execution dispatch and its verdicts.
        store.jdbc.sql("""
                UPDATE invariant.diagnoses SET state='ERROR',reason_code='DIAGNOSIS_DEADLINE',completed_at=clock_timestamp()
                WHERE completed_at IS NULL AND (created_at<clock_timestamp()-interval '2 minutes'
                    OR started_at<clock_timestamp()-interval '20 seconds')
                """).update();
        Job job = store.jdbc.sql("""
                WITH next AS (SELECT project_id,id FROM invariant.diagnoses
                    WHERE state='QUEUED' ORDER BY created_at,id LIMIT 1 FOR UPDATE SKIP LOCKED)
                UPDATE invariant.diagnoses d SET state='RUNNING',started_at=clock_timestamp()
                FROM next WHERE (d.project_id,d.id)=(next.project_id,next.id)
                RETURNING d.project_id,d.id,d.run_case_id
                """).query((row,n) -> new Job(uuid(row,"project_id"),uuid(row,"id"),uuid(row,"run_case_id")))
                .optional().orElse(null);
        if (job == null) {
            return;
        }
        Subject subject = subject(job.result());
        var items = evidence.providerInput(job.project(),job.result());
        if (!subject.enabled() || subject.expired() || items.isEmpty()) {
            finish(job,"INSUFFICIENT_EVIDENCE","USABLE_EVIDENCE_UNAVAILABLE",null);
            return;
        }
        DiagnosisProviderSettingsService.Credentials credentials;
        try {
            credentials = providerSettings.credentials(job.project());
        } catch (IllegalStateException invalidSettings) {
            finish(job, "ERROR", "PROVIDER_CONFIGURATION_ERROR", null);
            return;
        }
        if (credentials == null && !provider.testMode()) {
            finish(job,"ERROR","PROVIDER_NOT_CONFIGURED",null);
            return;
        }
        DiagnosisProvider.Answer answer;
        try {
            answer = provider.analyze(credentials, items);
        } catch (DiagnosisProvider.Rejected rejected) {
            finish(job,"ERROR",rejected.reason(),null);
            return;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            finish(job,"ERROR","PROVIDER_INTERRUPTED",null);
            return;
        } catch (Exception failed) {
            finish(job,"ERROR","PROVIDER_ERROR",null);
            return;
        }
        if (answer.output() == null) {
            finish(job,"INSUFFICIENT_EVIDENCE","MODEL_ABSTAINED",answer);
        } else {
            finish(job,"COMPLETED",null,answer);
        }
    }

    private void finish(Job job, String state, String reason, DiagnosisProvider.Answer answer) {
        transactions.executeWithoutResult(tx -> {
            projects.lock(job.project());
            boolean expired = subject(job.result()).expired();
            int changed = store.jdbc.sql("""
                    UPDATE invariant.diagnoses SET state=CAST(:state AS invariant.diagnosis_state),reason_code=:reason,
                        model_metadata=CAST(:metadata AS jsonb),completed_at=clock_timestamp()
                    WHERE project_id=:project AND id=:id AND state='RUNNING'
                    """).param("project",job.project()).param("id",job.id()).param("state",expired ? "INSUFFICIENT_EVIDENCE" : state)
                    .param("reason",expired ? "EVIDENCE_EXPIRED" : reason)
                    .param("metadata",expired || answer == null ? null : JSON.writeValueAsString(answer.metadata())).update();
            if (changed == 1 && !expired && answer != null && answer.output() != null) {
                store.jdbc.sql("""
                        INSERT INTO invariant.diagnosis_outputs (project_id,diagnosis_id,content)
                        VALUES (:project,:id,CAST(:content AS jsonb))
                        """).param("project",job.project()).param("id",job.id())
                        .param("content",JSON.writeValueAsString(answer.output())).update();
                for (JsonNode ref : answer.output().path("evidenceIds")) {
                    store.jdbc.sql("""
                            INSERT INTO invariant.diagnosis_evidence (project_id,run_case_id,diagnosis_id,evidence_id)
                            VALUES (:project,:case,:id,:evidence)
                            """).param("project",job.project()).param("case",job.result()).param("id",job.id())
                            .param("evidence",UUID.fromString(ref.asString())).update();
                }
            }
        });
    }

}
