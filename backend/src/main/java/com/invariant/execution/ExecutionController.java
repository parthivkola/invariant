package com.invariant.execution;

import java.io.IOException;
import java.net.URI;
import java.security.Principal;
import java.util.UUID;

import com.invariant.api.ApiInput;
import com.invariant.security.HostedWorkspace;
import com.invariant.api.Pagination;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.http.ResponseEntity;
import org.springframework.http.MediaType;
import com.invariant.api.ApiError;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@RestController
@RequestMapping("/api/v1")
class ExecutionController {
    private final BaselineService baselines;
    private final RunReadService runs;
    private final ReviewService reviews;
    private final AgentReadService agentRead;
    private final CiTokens ci;
    private final DiagnosticEvidence evidence;
    private final DiagnosisService diagnosis;

    ExecutionController(BaselineService baselines, RunReadService runs, ReviewService reviews, AgentReadService agentRead,
                        CiTokens ci, DiagnosticEvidence evidence, DiagnosisService diagnosis) {
        this.baselines = baselines;
        this.runs = runs;
        this.reviews = reviews;
        this.agentRead = agentRead;
        this.ci = ci;
        this.evidence = evidence;
        this.diagnosis = diagnosis;
    }

    @PostMapping(value="/projects/{projectId}/run-evidence", consumes="application/json")
    ResponseEntity<JsonNode> uploadEvidence(@PathVariable String projectId,
            @RequestHeader(value="Idempotency-Key",required=false) String key, HttpServletRequest request,
            Principal member) throws IOException {
        UUID project = ApiInput.id(projectId);
        var actor = ci.authorize(request,"runs:submit");
        if (actor != null && !actor.project().equals(project)) {
            throw ApiError.notFound();
        }
        return ResponseEntity.status(201).body(evidence.upload(project,
                actor == null ? member.getName() : actor.id().toString(), actor == null ? "MEMBER" : "CI",
                key, ApiInput.body(request,1024)));
    }

    @GetMapping("/results/{resultId}/diagnosis")
    JsonNode diagnosis(@PathVariable String resultId) {
        return diagnosis.read(ApiInput.id(resultId));
    }

    @PostMapping("/results/{resultId}/diagnosis")
    ResponseEntity<JsonNode> diagnose(@PathVariable String resultId, Principal member,
            @RequestHeader(value="Idempotency-Key",required=false) String key) {
        return ResponseEntity.accepted().body(diagnosis.request(ApiInput.id(resultId),member.getName(),key));
    }

    @GetMapping("/results/{resultId}/evidence/{evidenceId}")
    JsonNode evidence(@PathVariable String resultId, @PathVariable String evidenceId) {
        return evidence.read(ApiInput.id(resultId),ApiInput.id(evidenceId));
    }

    @GetMapping("/projects/{projectId}/trends")
    JsonNode trends(@PathVariable String projectId, @RequestParam(required=false) String fixtureId) {
        return runs.trends(ApiInput.id(projectId),fixtureId == null ? null : ApiInput.id(fixtureId));
    }

    @GetMapping("/projects/{projectId}/agents")
    Pagination.Page<JsonNode> agents(@PathVariable String projectId, @RequestParam(required=false) String limit,
            @RequestParam(required=false) String cursor, HttpSession session) {
        return agentRead.list(ApiInput.id(projectId),limit,cursor,session.getId());
    }

    @GetMapping("/agents/{id}")
    JsonNode agent(@PathVariable String id) {
        return agentRead.read(ApiInput.id(id));
    }

    @GetMapping("/projects/{projectId}/baselines")
    Pagination.Page<JsonNode> baselineList(@PathVariable String projectId,
            @RequestParam(required=false) String limit, @RequestParam(required=false) String cursor, HttpSession session) {
        return baselines.list(ApiInput.id(projectId),limit,cursor,session.getId());
    }

    @PostMapping(value="/projects/{projectId}/baselines", consumes="application/json")
    ResponseEntity<JsonNode> capture(@PathVariable String projectId,
            @RequestHeader(value="Idempotency-Key",required=false) String key, HttpServletRequest request, Principal member)
            throws IOException {
        return accepted(baselines.schedule(ApiInput.id(projectId),member.getName(),key,ApiInput.body(request),false,null));
    }

    @GetMapping("/baselines/{id}")
    ResponseEntity<JsonNode> baseline(@PathVariable String id) {
        var item = baselines.read(ApiInput.id(id));
        return ResponseEntity.ok().eTag(item.etag()).body(item.body());
    }

    @GetMapping("/baselines/{id}/results")
    Pagination.Page<JsonNode> baselineResults(@PathVariable String id,
            @RequestParam(required=false) String limit, @RequestParam(required=false) String cursor, HttpSession session) {
        return runs.baselineResults(ApiInput.id(id),limit,cursor,session.getId());
    }

    @GetMapping("/baselines/{id}/results/{result}")
    JsonNode snapshot(@PathVariable String id, @PathVariable String result) {
        return runs.baselineResult(ApiInput.id(id),ApiInput.id(result),false);
    }

    @GetMapping("/baselines/{id}/fixtures/{fixture}/result")
    JsonNode snapshotForFixture(@PathVariable String id, @PathVariable String fixture) {
        return runs.baselineResult(ApiInput.id(id),ApiInput.id(fixture),true);
    }

    @PostMapping(value="/baselines/{id}/approve", consumes="application/json")
    ResponseEntity<JsonNode> approve(@PathVariable String id,
            @RequestHeader(value="Idempotency-Key",required=false) String key,
            @RequestHeader(value="If-Match",required=false) String etag, HttpServletRequest request, Principal member)
            throws IOException {
        var write = baselines.approve(ApiInput.id(id),member.getName(),key,etag,ApiInput.body(request));
        return ResponseEntity.ok().eTag(write.etag()).body(write.body());
    }

    @PostMapping("/baselines/{id}/retire")
    ResponseEntity<Void> retire(@PathVariable String id, @RequestHeader(value="If-Match",required=false) String etag) {
        return ResponseEntity.noContent().eTag(baselines.retire(ApiInput.id(id),etag)).build();
    }

    @PostMapping(value="/runs", consumes="application/json")
    ResponseEntity<JsonNode> replay(@RequestHeader(value="Idempotency-Key",required=false) String key,
                                    HttpServletRequest request, Principal member) throws IOException {
        JsonNode input = ApiInput.body(request);
        var actor = ci.authorize(request,"runs:submit");
        var project = baselines.replayProject(ExecutionStore.inputId(input,"baselineRevisionId"),
                HostedWorkspace.projectWorkspace(request), actor);
        return accepted(baselines.schedule(project,actor == null ? member.getName() : null,
                key,input,true,actor == null ? null : actor.id()));
    }

    @GetMapping("/runs")
    Pagination.Page<JsonNode> runList(@RequestParam(required=false) String projectId,
            @RequestParam(required=false) String mode, @RequestParam(required=false) String status,
            @RequestParam(required=false) String verdict, @RequestParam(required=false) String commitSha,
            @RequestParam(required=false) String limit, @RequestParam(required=false) String cursor, HttpSession session, HttpServletRequest request) {
        return runs.list(projectId,mode,status,verdict,commitSha,limit,cursor,session.getId(),
                HostedWorkspace.projectWorkspace(request));
    }

    @GetMapping("/projects/{id}/overview")
    JsonNode overview(@PathVariable String id) {
        return runs.overview(ApiInput.id(id));
    }

    @GetMapping("/runs/{id}/report")
    ResponseEntity<byte[]> report(@PathVariable String id, @RequestParam(defaultValue="json") String format, HttpServletRequest request) {
        if (!format.equals("json") && !format.equals("junit")) {
            throw ApiError.invalid("/format","UNSUPPORTED_REPORT_FORMAT");
        }
        var runId = ApiInput.id(id);
        ci.requireOwned(ci.authorize(request,"runs:read"),runId,"run");
        JsonNode report = runs.report(runId);
        boolean junit = format.equals("junit");
        byte[] body = junit ? RunReport.junit(report) : ExecutionStore.JSON.writeValueAsBytes(report);
        return ResponseEntity.ok().contentType(junit ? MediaType.APPLICATION_XML : MediaType.APPLICATION_JSON)
                .header("Cache-Control","no-store")
                .header("Content-Disposition","attachment; filename=invariant-" + runId + (junit ? ".xml" : ".json"))
                .body(body);
    }

    @GetMapping("/runs/{id}")
    JsonNode run(@PathVariable String id, HttpServletRequest request) {
        var run = ApiInput.id(id);
        ci.requireOwned(ci.authorize(request,"runs:read"),run,"run");
        return runs.run(run);
    }

    @GetMapping("/runs/{id}/results")
    Pagination.Page<JsonNode> results(@PathVariable String id, @RequestParam(required=false) String limit,
            @RequestParam(required=false) String cursor, @RequestParam(required=false) String severity, HttpServletRequest request) {
        var run = ApiInput.id(id);
        var actor = ci.authorize(request,"runs:read");
        ci.requireOwned(actor,run,"run");
        String caller = actor == null ? request.getSession().getId() : "ci:" + actor.id();
        return runs.results(run,limit,cursor,caller,severity);
    }

    @GetMapping("/results/{id}")
    JsonNode result(@PathVariable String id, HttpServletRequest request) {
        var result = ApiInput.id(id);
        ci.requireOwned(ci.authorize(request,"runs:read"),result,"result");
        return runs.result(result);
    }

    @PostMapping(value="/results/{id}/policy-preview", consumes="application/json")
    JsonNode previewPolicy(@PathVariable String id, HttpServletRequest request) throws IOException {
        return runs.previewPolicy(ApiInput.id(id),ApiInput.body(request,16384));
    }

    @GetMapping("/{collection:baselines|results}/{id}/reviews")
    Pagination.Page<JsonNode> reviewList(@PathVariable String collection, @PathVariable String id,
            @RequestParam(required=false) String limit, @RequestParam(required=false) String cursor, HttpSession session) {
        return reviews.list(subject(collection),ApiInput.id(id),limit,cursor,session.getId());
    }

    @PostMapping(value="/{collection:baselines|results}/{id}/reviews", consumes="application/json")
    ResponseEntity<JsonNode> review(@PathVariable String collection, @PathVariable String id,
            @RequestHeader(value="Idempotency-Key",required=false) String key, HttpServletRequest request, Principal member)
            throws IOException {
        return ResponseEntity.status(201).body(reviews.append(subject(collection),ApiInput.id(id),member.getName(),
                key,ApiInput.body(request)));
    }

    private static String subject(String collection) {
        return collection.equals("baselines") ? "baseline" : "result";
    }

    private static ResponseEntity<JsonNode> accepted(JsonNode body) {
        return ResponseEntity.accepted().location(URI.create("/api/v1/runs/" + body.path("runId").asString())).body(body);
    }
}
