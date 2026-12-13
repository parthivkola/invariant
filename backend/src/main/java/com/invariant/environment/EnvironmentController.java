package com.invariant.environment;

import java.io.IOException;

import com.invariant.api.ApiInput;
import com.invariant.api.Pagination.Page;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
class EnvironmentController {
    private final EnvironmentService environments;

    EnvironmentController(EnvironmentService environments) {
        this.environments = environments;
    }

    @GetMapping("/projects/{projectId}/environments")
    Page<EnvironmentService.View> list(@PathVariable String projectId, @RequestParam(required = false) String limit,
                                       @RequestParam(required = false) String cursor, HttpSession session) {
        return environments.list(ApiInput.id(projectId), limit, cursor, session.getId());
    }

    @PostMapping(value = "/projects/{projectId}/environments", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<EnvironmentService.View> create(@PathVariable String projectId, HttpServletRequest request)
            throws IOException {
        return response(201, environments.create(ApiInput.id(projectId), ApiInput.body(request)));
    }

    @GetMapping("/environments/{environmentId}")
    ResponseEntity<EnvironmentService.View> read(@PathVariable String environmentId) {
        return response(200, environments.read(ApiInput.id(environmentId)));
    }

    @PatchMapping(value = "/environments/{environmentId}", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<EnvironmentService.View> update(@PathVariable String environmentId,
            @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            HttpServletRequest request) throws IOException {
        return response(200, environments.update(ApiInput.id(environmentId), ifMatch, ApiInput.body(request)));
    }

    @DeleteMapping("/environments/{environmentId}")
    ResponseEntity<Void> retire(@PathVariable String environmentId,
            @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
        var retired = environments.retire(ApiInput.id(environmentId), ifMatch);
        return ResponseEntity.noContent().eTag(retired.etag()).build();
    }

    private ResponseEntity<EnvironmentService.View> response(int status, EnvironmentService.Environment environment) {
        return ResponseEntity.status(status).eTag(environment.etag()).body(environment.view());
    }
}
