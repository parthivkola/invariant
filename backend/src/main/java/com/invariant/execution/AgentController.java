package com.invariant.execution;

import java.io.IOException;
import java.security.Principal;
import java.util.UUID;

import com.invariant.api.ApiError;
import com.invariant.api.ApiInput;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@RestController
@RequestMapping("/api/v1")
@ConditionalOnProperty(name="invariant.dispatch.enabled", havingValue="true")
class AgentController {
    private final AgentProtocol agents;

    private final CiTokens ci;

    AgentController(AgentProtocol agents, CiTokens ci) {
        this.agents = agents;
        this.ci = ci;
    }

    @PostMapping(value="/projects/{id}/agent-enrollments",consumes="application/json")
    ResponseEntity<JsonNode> projectEnrollment(@PathVariable String id, Principal member, HttpServletRequest request)
            throws IOException {
        secure(request);
        return secret(agents.issue(ApiInput.id(id),false,"MEMBER",member.getName(),correlation(request),ApiInput.body(request)));
    }

    @PostMapping(value="/runs/{id}/agent-enrollments",consumes="application/json")
    ResponseEntity<JsonNode> runEnrollment(@PathVariable String id, Principal member, HttpServletRequest request)
            throws IOException {
        secure(request);
        UUID run = ApiInput.id(id);
        var actor = ci.authorize(request,"agents:bootstrap");
        ci.requireOwned(actor,run,"run");
        return secret(agents.issue(run,true,actor == null ? "MEMBER" : "CI",
                actor == null ? member.getName() : actor.id().toString(),correlation(request),ApiInput.body(request)));
    }

    @DeleteMapping("/agent-enrollments/{id}")
    ResponseEntity<Void> invalidate(@PathVariable String id, Principal member, HttpServletRequest request) {
        secure(request);
        agents.invalidate(ApiInput.id(id),member.getName(),correlation(request));
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/agents/{id}/environments")
    ResponseEntity<JsonNode> bindings(@PathVariable String id, HttpServletRequest request) {
        secure(request);
        var bindings = agents.bindings(ApiInput.id(id));
        return ResponseEntity.ok().eTag(bindings.etag()).body(bindings.body());
    }

    @PutMapping(value="/agents/{id}/environments",consumes="application/json")
    ResponseEntity<JsonNode> replaceBindings(@PathVariable String id, Principal member, HttpServletRequest request)
            throws IOException {
        secure(request);
        var bindings = agents.replaceBindings(ApiInput.id(id),request.getHeader("If-Match"),member.getName(),
                correlation(request),ApiInput.body(request));
        return ResponseEntity.ok().eTag(bindings.etag()).body(bindings.body());
    }

    @PostMapping("/agents/{id}/revoke")
    ResponseEntity<Void> revoke(@PathVariable String id, Principal member, HttpServletRequest request) {
        secure(request);
        UUID agent = ApiInput.id(id);
        var actor = ci.authorize(request,"agents:bootstrap");
        ci.requireOwned(actor,agent,"agent");
        agents.revoke(agent,actor == null ? "MEMBER" : "CI",
                actor == null ? member.getName() : actor.id().toString(),correlation(request));
        return ResponseEntity.noContent().build();
    }

    @PostMapping(value="/agents/enroll",consumes="application/json")
    ResponseEntity<JsonNode> enroll(HttpServletRequest request) throws IOException {
        return secret(agents.enroll(bearer(request),ApiInput.body(request),correlation(request)));
    }

    @PostMapping(value="/agents/heartbeat",consumes="application/json")
    JsonNode heartbeat(HttpServletRequest request) throws IOException {
        return agents.heartbeat(bearer(request),protocol(request),ApiInput.body(request));
    }

    @PostMapping(value="/agents/tasks/claim",consumes="application/json")
    ResponseEntity<JsonNode> claim(HttpServletRequest request) throws IOException {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(agents.claim(bearer(request),protocol(request),ApiInput.body(request),correlation(request)));
    }

    @PostMapping(value="/agents/tasks/{taskId}/heartbeat",consumes="application/json")
    JsonNode renew(@PathVariable String taskId, HttpServletRequest request) throws IOException {
        return agents.renew(bearer(request),protocol(request),ApiInput.id(taskId),ApiInput.body(request));
    }

    @PostMapping(value="/agents/tasks/{taskId}/result",consumes="application/json")
    JsonNode result(@PathVariable String taskId, HttpServletRequest request) throws IOException {
        return agents.result(bearer(request),protocol(request),ApiInput.id(taskId),request.getHeader("Idempotency-Key"),
                ApiInput.body(request,2 * 1024 * 1024));
    }

    private static ResponseEntity<JsonNode> secret(JsonNode result) {
        return ResponseEntity.status(201).cacheControl(CacheControl.noStore()).body(result);
    }

    private static String bearer(HttpServletRequest request) {
        secure(request);
        String value = request.getHeader("Authorization");
        if (value == null || !value.regionMatches(true,0,"Bearer ",0,7)
                || !value.substring(7).matches("[A-Za-z0-9_-]{43}")) {
            throw AgentProtocol.invalid();
        }
        return value.substring(7);
    }

    private static void secure(HttpServletRequest request) {
        if (!request.isSecure()) {
            throw new ApiError(403,"HTTPS_REQUIRED","Use HTTPS for agent operations.");
        }
    }

    private static String protocol(HttpServletRequest request) {
        return request.getHeader("X-Agent-Protocol-Version");
    }

    private static UUID correlation(HttpServletRequest request) {
        return UUID.fromString((String) request.getAttribute(ApiError.CORRELATION));
    }
}
