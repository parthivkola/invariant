package com.invariant.comparison;

import java.util.List;
import java.util.Map;

import tools.jackson.databind.JsonNode;

/** Redaction pointers distinguish removed evidence from fields the target omitted. */
public record Observation(
        int status,
        Map<String, List<String>> headers,
        BodyState bodyState,
        JsonNode body,
        long elapsedMs,
        List<String> redactedPaths,
        List<String> redactedHeaders
) {
    public enum BodyState {
        JSON, EMPTY, REDACTED, INVALID_JSON, UNSUPPORTED_CONTENT_TYPE, TRUNCATED
    }
}
