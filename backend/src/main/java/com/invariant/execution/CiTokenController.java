package com.invariant.execution;

import java.io.IOException;
import java.security.Principal;
import java.util.UUID;
import com.invariant.api.ApiError;
import com.invariant.api.ApiInput;
import com.invariant.api.Pagination;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@RestController
@RequestMapping("/api/v1")
class CiTokenController {
    private final CiTokens tokens;

    CiTokenController(CiTokens tokens) {
        this.tokens = tokens;
    }

    @GetMapping("/projects/{id}/ci-tokens")
    Pagination.Page<JsonNode> list(@PathVariable String id, HttpSession session,
            @RequestParam(required=false) String limit, @RequestParam(required=false) String cursor) {
        return tokens.list(ApiInput.id(id),session.getId(),limit,cursor);
    }

    @PostMapping(value="/projects/{id}/ci-tokens",consumes="application/json")
    ResponseEntity<JsonNode> issue(@PathVariable String id, Principal member, HttpServletRequest request)
            throws IOException {
        var result = tokens.issue(ApiInput.id(id),member.getName(),
                UUID.fromString((String)request.getAttribute(ApiError.CORRELATION)),ApiInput.body(request));
        return ResponseEntity.status(201).header("Cache-Control","no-store").body(result);
    }

    @PostMapping("/ci-tokens/{id}/revoke")
    ResponseEntity<Void> revoke(@PathVariable String id, Principal member, HttpServletRequest request) {
        tokens.revoke(ApiInput.id(id),member.getName(),UUID.fromString((String)request.getAttribute(ApiError.CORRELATION)));
        return ResponseEntity.noContent().build();
    }
}
