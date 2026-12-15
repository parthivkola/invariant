package com.invariant.execution;

import java.io.IOException;
import java.util.UUID;

import com.invariant.api.ApiError;
import com.invariant.api.ApiInput;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@RestController
@Profile("local-workspace & !hosted")
@ConditionalOnProperty(name="invariant.dispatch.enabled", havingValue="false", matchIfMissing=true)
@RequestMapping("/api/v1/local-execution/runs/{runId}")
class LocalExecutionController {
    private final ExecutionService execution;

    LocalExecutionController(ExecutionService execution) {
        this.execution = execution;
    }

    @PostMapping("/claim")
    ResponseEntity<JsonNode> claim(@PathVariable String runId, HttpServletRequest request) {
        JsonNode claim = execution.claim(ApiInput.id(runId), UUID.fromString((String) request.getAttribute(ApiError.CORRELATION)));
        return claim == null ? ResponseEntity.noContent().build() : ResponseEntity.ok().body(claim);
    }

    @PostMapping(value="/tasks/{taskId}/result", consumes="application/json")
    JsonNode result(@PathVariable String runId, @PathVariable String taskId,
            @RequestHeader(value="Idempotency-Key",required=false) String key, HttpServletRequest request) throws IOException {
        return execution.result(ApiInput.id(runId),ApiInput.id(taskId),key,ApiInput.body(request,2 * 1024 * 1024));
    }
}
