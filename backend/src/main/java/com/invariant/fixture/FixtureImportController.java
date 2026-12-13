package com.invariant.fixture;

import java.io.IOException;
import java.security.Principal;

import com.invariant.api.ApiError;
import com.invariant.api.ApiInput;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/projects/{projectId}/test-cases/imports")
class FixtureImportController {
    private final FixtureImportService imports;

    FixtureImportController(FixtureImportService imports) {
        this.imports = imports;
    }

    @PostMapping(value = "/preview", consumes = MediaType.APPLICATION_JSON_VALUE)
    FixtureImportService.Preview preview(@PathVariable String projectId, HttpServletRequest request, Principal principal)
            throws IOException {
        return imports.preview(ApiInput.id(projectId), principal.getName(), ApiInput.body(request));
    }

    @PostMapping("/{previewId}/commit")
    ResponseEntity<FixtureImportService.Commit> commit(@PathVariable String projectId, @PathVariable String previewId,
            @RequestHeader(name = "Idempotency-Key", required = false) String key,
            HttpServletRequest request, Principal principal) throws IOException {
        if (request.getInputStream().read() != -1) {
            throw new ApiError(400, "MALFORMED_REQUEST", "Confirm the preview without a request body.");
        }
        return ResponseEntity.status(201).body(imports.commit(ApiInput.id(projectId), ApiInput.id(previewId),
                principal.getName(), key));
    }
}
