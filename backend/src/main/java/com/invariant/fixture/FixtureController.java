package com.invariant.fixture;

import java.io.IOException;
import java.security.Principal;

import com.invariant.api.ApiInput;
import com.invariant.api.Pagination.Page;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
class FixtureController {
    private final FixtureService fixtures;

    FixtureController(FixtureService fixtures) {
        this.fixtures = fixtures;
    }

    @GetMapping("/projects/{projectId}/test-cases")
    Page<FixtureService.View> list(@PathVariable String projectId, @RequestParam(required = false) String limit,
            @RequestParam(required = false) String cursor, @RequestParam(required = false) String q,
            @RequestParam(required = false) String method, @RequestParam(required = false) String validation,
            @RequestParam(required = false) String status, HttpSession session) {
        return fixtures.list(ApiInput.id(projectId), limit, cursor, session.getId(),
                new FixtureService.Filters(q, method, validation, status));
    }

    @PostMapping(value = "/projects/{projectId}/test-cases", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<FixtureService.View> create(@PathVariable String projectId,
            @RequestHeader(name = "Idempotency-Key", required = false) String key, HttpServletRequest request,
            Principal principal) throws IOException {
        return written(fixtures.create(ApiInput.id(projectId), principal.getName(), key, ApiInput.body(request)));
    }

    @PostMapping(value = "/projects/{projectId}/test-cases/validate", consumes = MediaType.APPLICATION_JSON_VALUE)
    FixtureService.Validation validate(@PathVariable String projectId, HttpServletRequest request) throws IOException {
        return fixtures.validate(ApiInput.id(projectId), ApiInput.body(request));
    }

    @GetMapping("/test-cases/{testCaseId}")
    ResponseEntity<FixtureService.View> read(@PathVariable String testCaseId) {
        var fixture = fixtures.read(ApiInput.id(testCaseId));
        return ResponseEntity.ok().eTag(fixture.etag()).body(fixture.view());
    }

    @GetMapping("/test-cases/{testCaseId}/revisions")
    Page<FixtureService.Revision> revisions(@PathVariable String testCaseId, @RequestParam(required = false) String limit,
            @RequestParam(required = false) String cursor, HttpSession session) {
        return fixtures.revisions(ApiInput.id(testCaseId), limit, cursor, session.getId());
    }

    @GetMapping("/test-cases/{testCaseId}/revisions/{revisionId}")
    FixtureService.Revision revision(@PathVariable String testCaseId, @PathVariable String revisionId) {
        return fixtures.revision(ApiInput.id(testCaseId), ApiInput.id(revisionId));
    }

    @PostMapping(value = "/test-cases/{testCaseId}/revisions", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<FixtureService.View> append(@PathVariable String testCaseId,
            @RequestHeader(name = "Idempotency-Key", required = false) String key,
            @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            HttpServletRequest request, Principal principal) throws IOException {
        return written(fixtures.append(ApiInput.id(testCaseId), principal.getName(), key, ifMatch, ApiInput.body(request)));
    }

    @PostMapping("/test-cases/{testCaseId}/retire")
    ResponseEntity<Void> retire(@PathVariable String testCaseId,
            @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
        return ResponseEntity.noContent().eTag(fixtures.retire(ApiInput.id(testCaseId), ifMatch).etag()).build();
    }

    private static ResponseEntity<FixtureService.View> written(FixtureService.WriteResult result) {
        return ResponseEntity.status(result.status()).eTag(result.etag()).body(result.view());
    }
}
