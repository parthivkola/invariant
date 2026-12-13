package com.invariant.comparison;

import tools.jackson.databind.JsonNode;

/** One comparison rule's outcome, located by a JSON Pointer in the response. */
public record Finding(
        String ruleId,
        Severity severity,
        String pointer,
        String reason,
        JsonNode expected,
        JsonNode actual
) {
    public enum Severity {
        BREAKING, WARNING, INFO, INCONCLUSIVE
    }
}
