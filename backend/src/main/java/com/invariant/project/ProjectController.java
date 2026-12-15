package com.invariant.project;

import java.io.IOException;

import com.invariant.api.ApiInput;
import com.invariant.security.HostedWorkspace;
import com.invariant.api.Pagination.Page;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/projects")
class ProjectController {
    private final ProjectService projects;

    ProjectController(ProjectService projects) {
        this.projects = projects;
    }

    @GetMapping
    Page<ProjectService.View> list(@RequestParam(required = false) String limit,
                                   @RequestParam(required = false) String cursor, HttpSession session, HttpServletRequest request) {
        return projects.list(limit, cursor, session.getId(), HostedWorkspace.projectWorkspace(request));
    }

    @GetMapping("/{projectId}")
    ResponseEntity<ProjectService.View> read(@PathVariable String projectId) {
        return response(200, projects.read(ApiInput.id(projectId)));
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ProjectService.View> create(HttpServletRequest request) throws IOException {
        return response(201, projects.create(ApiInput.body(request), HostedWorkspace.projectWorkspace(request)));
    }

    @PatchMapping(value = "/{projectId}", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ProjectService.View> update(@PathVariable String projectId,
            @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            HttpServletRequest request) throws IOException {
        return response(200, projects.update(ApiInput.id(projectId), ifMatch, ApiInput.body(request)));
    }

    private ResponseEntity<ProjectService.View> response(int status, ProjectService.Project project) {
        return ResponseEntity.status(status).eTag(project.etag()).body(project.view());
    }
}
