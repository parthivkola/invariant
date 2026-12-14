package com.invariant.execution;

import static com.invariant.execution.ExecutionStore.*;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import com.invariant.api.ApiError;
import com.invariant.api.ApiInput;
import com.invariant.comparison.ComparisonPolicy;
import com.invariant.comparison.Observation;
import com.invariant.comparison.Pointers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

final class RunEvidence {
    private RunEvidence() {}

    static Observation read(JsonNode node, ComparisonPolicy policy, JsonNode redaction, JsonNode requestHeaders) {
        ApiInput.object(node, "/observation", "status", "headers", "bodyState", "body", "redactedPaths",
                "redactedHeaders", "elapsedMs");
        int status = ApiInput.number(node.path("status"), "/observation/status", 599);
        long elapsed = node.path("elapsedMs").asLong(-1);
        if (status < 100 || elapsed < 0 || elapsed > Integer.MAX_VALUE || !node.path("elapsedMs").isIntegralNumber()) {
            throw invalid();
        }
        Observation.BodyState state;
        try {
            state = Observation.BodyState.valueOf(node.path("bodyState").asString(""));
        } catch (IllegalArgumentException e) {
            throw invalid();
        }

        Set<String> filtered = new TreeSet<>(List.of("authorization", "proxy-authorization", "cookie",
                "set-cookie", "x-api-key"));
        redaction.path("removeHeaders").forEach(h -> filtered.add(h.asString()));
        requestHeaders.properties().forEach(h -> {
            if (h.getValue().has("secretRef")) {
                filtered.add(h.getKey());
            }
        });

        JsonNode submitted = node.path("headers");
        if (!submitted.isObject()) {
            throw invalid();
        }
        Map<String, List<String>> headers = new TreeMap<>();
        for (var field : submitted.properties()) {
            String name = field.getKey();
            if (filtered.contains(name) || (!name.equals("content-type") && !policy.comparedHeaders().contains(name))) {
                throw invalid();
            }
            if (!field.getValue().isArray() || field.getValue().isEmpty()) {
                throw invalid();
            }
            List<String> values = new ArrayList<>();
            for (JsonNode value : field.getValue()) {
                String text = ApiInput.text(value, "/observation/headers/" + name, false);
                if (text.length() > 8192 || text.chars().anyMatch(c -> c < 32 && c != 9 || c == 127)) {
                    throw invalid();
                }
                values.add(text);
            }
            if (name.equals("content-type") && (values.size() != 1
                    || !values.getFirst().matches("[a-z0-9!#$&^_.+-]+/[a-z0-9!#$&^_.+-]+"))) {
                throw invalid();
            }
            headers.put(name, values);
        }
        JsonNode body = node.get("body");
        if ((state == Observation.BodyState.JSON) != (body != null)) {
            throw invalid();
        }
        List<String> paths = array(node, "redactedPaths", true);
        List<String> removedHeaders = array(node, "redactedHeaders", false);
        Set<String> rules = new TreeSet<>();
        redaction.path("removeBodyPaths").forEach(rule -> rules.add(rule.asString()));
        if (!filtered.containsAll(removedHeaders) || !rules.containsAll(paths)
                || (state == Observation.BodyState.REDACTED && !paths.equals(List.of("")))
                || (state != Observation.BodyState.JSON && state != Observation.BodyState.REDACTED && !paths.isEmpty())) {
            throw invalid();
        }
        if (body != null) {
            boundedTree(body, 0, 16384);
            for (String path : rules) {
                if (!body.at(path).isMissingNode()) {
                    throw invalid();
                }
            }
        }
        return new Observation(status, headers, state, body, elapsed, paths, removedHeaders);
    }

    private static int boundedTree(JsonNode node, int depth, int remaining) {
        // PostgreSQL JSONB rejects NUL and supports a bounded range of numeric exponents.
        if (--remaining < 0 || depth > 64 || node.isTextual() && node.asString().indexOf(0) >= 0
                || node.isNumber() && Math.abs((long) node.decimalValue().scale()) > 1024
                || node.isNumber() && node.asString().length() > 1152) {
            throw invalid();
        }
        for (String name : node.propertyNames()) {
            if (name.indexOf(0) >= 0 || name.length() > 2048) {
                throw invalid();
            }
        }
        for (JsonNode child : node) {
            remaining = boundedTree(child, depth + 1, remaining);
        }
        return remaining;
    }

    private static List<String> array(JsonNode node, String name, boolean pointers) {
        if (!node.has(name)) {
            return List.of();
        }
        JsonNode source = node.path(name);
        if (!source.isArray()) {
            throw invalid();
        }
        var values = new TreeSet<String>();
        for (JsonNode value : source) {
            String text = ApiInput.text(value, "/observation/" + name, false);
            if (pointers && !Pointers.valid(text) || !values.add(text)) {
                throw invalid();
            }
        }
        return List.copyOf(values);
    }

    static ObjectNode observation(ResultSet rs) throws SQLException {
        ObjectNode observation = JSON.createObjectNode().put("status", rs.getInt("http_status"))
                .put("bodyState", rs.getString("body_state")).put("elapsedMs", rs.getInt("elapsed_ms"));
        observation.set("headers", json(rs, "selected_headers"));
        JsonNode body = json(rs, "normalized_body");
        if (body != null) {
            observation.set("body", body);
        }
        var paths = observation.putArray("redactedPaths");
        var headers = observation.putArray("redactedHeaders");
        for (JsonNode issue : json(rs, "evidence_issues")) {
            if (issue.path("code").asString().equals("REMOVED_BODY_PATH")) {
                paths.add(issue.path("path").asString());
            } else if (issue.path("code").asString().equals("REMOVED_HEADER")) {
                headers.add(issue.path("path").asString());
            }
        }
        return observation;
    }

    static ApiError invalid() {
        return ApiError.invalid("/observation", "INVALID_SANITIZED_EVIDENCE");
    }
}
