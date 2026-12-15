package com.invariant.execution;

import static com.invariant.execution.ExecutionStore.*;

import java.util.List;
import java.util.UUID;

import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

@Component
final class LatencyRollups {
    static final int SAMPLE_COUNT = 10;
    private final ExecutionStore store;

    LatencyRollups(ExecutionStore store) {
        this.store = store;
    }

    private record SampleSet(UUID id, boolean warmed, List<Integer> durations, JsonNode reference, JsonNode referenceTestbed) {}

    // Called under the execution transaction. A rollup is written once, before a case settles.
    void settle(ExecutionService.Run run, UUID caseId) {
        var ready = store.jdbc.sql("""
                SELECT c.id, source.latency_summary AS reference, capture.declared_testbed AS reference_testbed,
                       bool_or(t.sample_phase='WARM_UP' AND r.evidence_complete AND r.http_status BETWEEN 200 AND 399) AS warmed,
                       array_agg(r.elapsed_ms ORDER BY r.elapsed_ms) FILTER (
                           WHERE t.sample_phase='MEASURED' AND r.evidence_complete AND r.http_status BETWEEN 200 AND 399
                       ) AS durations
                FROM invariant.run_cases c
                JOIN invariant.execution_tasks t ON (t.project_id,t.run_case_id)=(c.project_id,c.id)
                LEFT JOIN invariant.task_results r ON (r.project_id,r.task_id)=(t.project_id,t.id)
                LEFT JOIN invariant.runs capture ON (capture.project_id,capture.baseline_id)=(c.project_id,:baseline)
                    AND capture.mode='CAPTURE' AND capture.id<>:run
                LEFT JOIN invariant.run_cases source ON (source.project_id,source.run_id,source.fixture_revision_id)
                    =(c.project_id,capture.id,c.fixture_revision_id)
                WHERE c.project_id=:project AND c.run_id=:run AND c.latency_summary IS NULL AND NOT t.is_mutation
                  AND (CAST(:caseId AS uuid) IS NULL OR c.id=:caseId)
                GROUP BY c.id,source.latency_summary,capture.declared_testbed
                HAVING bool_and(t.state IN ('SUCCEEDED','TERMINAL_ERROR'))
                    AND (bool_or(t.sample_phase='MEASURED') OR :gate)
                """).param("project",run.project()).param("run",run.id()).param("baseline",run.baseline())
                .param("gate",run.latencyGate()).param("caseId",caseId).query((rs,n) -> {
                    var values = rs.getArray("durations");
                    return new SampleSet(uuid(rs,"id"),rs.getBoolean("warmed"),
                            values == null ? List.of() : List.of((Integer[]) values.getArray()),
                            json(rs,"reference"),json(rs,"reference_testbed"));
                }).list();
        for (SampleSet samples : ready) {
            ObjectNode summary = summarize(run, samples);
            store.jdbc.sql("""
                    UPDATE invariant.run_cases SET latency_summary=CAST(:summary AS jsonb)
                    WHERE project_id=:project AND run_id=:run AND id=:id
                    """).param("project",run.project()).param("run",run.id()).param("id",samples.id())
                    .param("summary",JSON.writeValueAsString(summary)).update();
            if (summary.path("deltaMs").asDouble() > 50 && summary.path("deltaPercent").asDouble() > 30) {
                store.jdbc.sql("""
                        INSERT INTO invariant.findings (project_id,id,run_id,run_case_id,rule_id,severity,pointer,reason_code)
                        VALUES (:project,gen_random_uuid(),:run,:id,'MEDIAN_LATENCY_REGRESSION',
                                CAST(:severity AS invariant.finding_severity),'','MEDIAN_LATENCY_REGRESSION')
                        """).param("project",run.project()).param("run",run.id()).param("id",samples.id())
                        .param("severity",run.latencyGate() ? "BREAKING" : "WARNING").update();
            }
        }
    }

    private static ObjectNode summarize(ExecutionService.Run run, SampleSet samples) {
        JsonNode reference = samples.reference();
        int count = samples.durations().size();
        int baselineCount = reference == null ? 0 : reference.path("candidateSampleCount").asInt();
        boolean usable = samples.warmed() && count == SAMPLE_COUNT;
        double baseline = reference == null ? 0 : reference.path("candidateMedianMs").asDouble();
        boolean comparable = run.replay() && usable && baseline > 0
                && reference.path("status").asString().equals("BASIC")
                && samples.referenceTestbed() != null && comparable(samples.referenceTestbed(),run.testbed(),false);
        var result = JSON.createObjectNode().put("baselineSampleCount",baselineCount).put("candidateSampleCount",count)
                .put("status",comparable ? "COMPARABLE" : !run.replay() && usable ? "BASIC" : "INCOMPARABLE");
        if (count > 0) {
            List<Integer> data = samples.durations();
            double median = (data.get((count - 1) / 2) + (double) data.get(count / 2)) / 2;
            result.put("candidateMedianMs",median).put("candidateP95Ms",data.get((int) Math.ceil(count * 0.95) - 1))
                    .put("exploratory",true);
            if (comparable) {
                double delta = median - baseline;
                result.put("baselineMedianMs",baseline).put("baselineP95Ms",reference.path("candidateP95Ms").asInt())
                        .put("deltaMs",delta).put("deltaPercent",100 * delta / baseline);
            }
        }
        return result;
    }
}
