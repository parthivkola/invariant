package com.invariant.execution;

import java.io.IOException;
import com.invariant.api.ApiInput;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Workspace-only API for project BYOK settings. Responses never contain the API key. */
@RestController
@RequestMapping("/api/v1/projects/{projectId}/llm-settings")
class DiagnosisProviderSettingsController {
    private final DiagnosisProviderSettingsService settings;

    DiagnosisProviderSettingsController(DiagnosisProviderSettingsService settings) {
        this.settings = settings;
    }

    @GetMapping
    ResponseEntity<DiagnosisProviderSettingsService.View> read(@PathVariable String projectId) {
        var view = settings.read(ApiInput.id(projectId));
        return ResponseEntity.ok().eTag(view.etag()).body(view);
    }

    @PutMapping(consumes="application/json")
    ResponseEntity<DiagnosisProviderSettingsService.View> save(@PathVariable String projectId,
            @RequestHeader(value="If-Match", required=false) String ifMatch, HttpServletRequest request) throws IOException {
        var view = settings.save(ApiInput.id(projectId), ifMatch, ApiInput.body(request));
        return ResponseEntity.ok().eTag(view.etag()).body(view);
    }
}
