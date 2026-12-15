package com.invariant.agent;

import static com.invariant.agent.AgentFailure.Code.PINNED_FORMAT_UNSUPPORTED;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

import com.invariant.comparison.ComparisonPolicy;
import com.invariant.comparison.DeterministicComparator;
import com.invariant.comparison.Observation;
import com.invariant.comparison.Pointers;
import com.invariant.comparison.ResponseSchema;
import com.invariant.fixture.Fixture;
import com.invariant.fixture.FixtureRequest;
import com.networknt.schema.Schema;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

record LocalTask(FixtureRequest request, ComparisonPolicy policy, Schema schema, boolean inferred,
                 Observation reference, JsonNode approvedTestbed, JsonNode testbed, Instant expires,
                 int timeoutMs, int responseCap, boolean mutationAllowed,
                 String environmentId, Set<String> hosts, Set<String> secretRefs,
                 List<String> removedPaths, Set<String> removedHeaders) {
    static final Pattern HEADER = Pattern.compile("[!#$%&'*+.^_\u0060|~0-9A-Za-z-]+");
    static final Pattern SECRET = Pattern.compile("[A-Za-z_][A-Za-z0-9_.-]*");
    static final Set<String> PROTECTED = Set.of("authorization", "proxy-authorization", "cookie",
            "set-cookie", "x-api-key");
    static final Set<String> MANAGED = Set.of("host", "content-length", "connection", "transfer-encoding",
            "expect", "upgrade", "trailer", "keep-alive", "te", "proxy-connection", "accept-encoding",
            "content-encoding");

    static LocalTask read(JsonNode claim) {
        if (number(claim, "fixtureFormatVersion", 1, Integer.MAX_VALUE) != Fixture.FORMAT_VERSION
                || number(claim, "redactionPolicyFormatVersion", 1, Integer.MAX_VALUE) != 1
                || !text(claim, "comparisonEngineVersion").equals(DeterministicComparator.VERSION)
) {
            throw new AgentFailure(PINNED_FORMAT_UNSUPPORTED);
        }

        JsonNode fixture = object(claim, "fixtureRevision");
        FixtureRequest request = request(object(fixture, "request"));
        int index = number(claim, "sampleIndex", 0, Integer.MAX_VALUE);
        String phase = text(claim, "samplePhase");
        boolean knownPhase = switch (phase) {
            case "FUNCTIONAL" -> index == 0;
            case "WARM_UP" -> index == 1;
            case "MEASURED" -> index >= 2;
            default -> false;
        };
        if (!knownPhase || (!phase.equals("FUNCTIONAL") && !Set.of("GET","HEAD","OPTIONS").contains(request.method().name()))) {
            throw new AgentFailure(PINNED_FORMAT_UNSUPPORTED);
        }
        ComparisonPolicy policy = policy(fixture.path("policy"));
        JsonNode environment = object(claim, "environment");
        JsonNode redaction = object(claim, "redactionPolicy");
        Set<String> removed = new HashSet<>(PROTECTED);
        for (String header : headers(redaction.path("removeHeaders"))) {
            require(!header.equals("content-type"));
            removed.add(header);
        }
        request.headers().forEach((name, value) -> {
            if (value instanceof FixtureRequest.SecretReference) {
                require(!name.equals("content-type"));
                removed.add(name);
            }
        });
        require(policy.comparedHeaders().stream().noneMatch(removed::contains));

        JsonNode schema = fixture.get("schema");
        Observation reference = null;
        JsonNode approvedTestbed = null;
        boolean inferred = false;
        switch (text(claim, "mode")) {
            case "CAPTURE" -> require(!claim.has("approvedReference"));
            case "REPLAY" -> {
                JsonNode approved = object(claim, "approvedReference");
                reference = observation(approved.path("observations").path(0), policy, removed);
                approvedTestbed = testbed(approved.path("testbed"));
                switch (text(approved, "schemaSource")) {
                    case "EXPLICIT" -> {
                        if (approved.has("schema")) {
                            require(schema == null || schema.equals(approved.path("schema")));
                            schema = approved.get("schema");
                        }
                        require(schema != null);
                    }
                    case "INFERRED", "NONE" -> {
                        require(schema == null);
                        inferred = text(approved, "schemaSource").equals("INFERRED");
                    }
                    default -> throw new IllegalArgumentException();
                }
            }
            default -> throw new IllegalArgumentException();
        }

        Instant lease = Instant.parse(text(claim, "leaseExpiresAt"));
        Instant deadline = Instant.parse(text(claim, "deadlineAt"));
        require(environment.path("retiredAt").isMissingNode() || environment.path("retiredAt").isNull());
        Set<String> hosts = new HashSet<>();
        strings(environment.path("allowedHosts")).forEach(host -> hosts.add(TargetRequest.host(host)));
        require(!hosts.isEmpty());
        number(claim, "concurrency", 1, 10);
        optionalLimit(environment, "concurrency", 10);
        return new LocalTask(request, policy, schema == null ? null : ResponseSchema.compile(schema), inferred,
                reference, approvedTestbed, testbed(claim.path("testbed")), lease.isBefore(deadline) ? lease : deadline,
                Math.min(number(claim, "timeoutMs", 1, Integer.MAX_VALUE), optionalLimit(environment, "timeoutMs", 5000)),
                Math.min(number(claim, "responseCapBytes", 1, Integer.MAX_VALUE), AgentJson.MAX_BODY),
                flag(claim, "mutationAllowed"), text(environment, "id"), Set.copyOf(hosts),
                Set.copyOf(strings(environment.path("secretRefs"))), pointers(redaction.path("removeBodyPaths"), false),
                Set.copyOf(removed));
    }

    private static FixtureRequest request(JsonNode value) {
        FixtureRequest.Method method = FixtureRequest.Method.valueOf(value.has("method")
                ? text(value, "method") : "GET");
        var query = new ArrayList<FixtureRequest.QueryParameter>();
        JsonNode pairs = value.path("query");
        require(pairs.isMissingNode() || pairs.isArray());
        for (JsonNode pair : pairs) {
            require(pair.path("value").isTextual());
            query.add(new FixtureRequest.QueryParameter(text(pair, "name"), pair.path("value").asString()));
        }

        Map<String, FixtureRequest.HeaderValue> headers = new TreeMap<>();
        JsonNode rawHeaders = value.path("headers");
        require(rawHeaders.isMissingNode() || rawHeaders.isObject());
        for (var entry : rawHeaders.properties()) {
            String name = header(entry.getKey());
            JsonNode raw = entry.getValue();
            require(!headers.containsKey(name) && !MANAGED.contains(name));
            if (raw.isTextual()) {
                require(!PROTECTED.contains(name) && TargetRequest.headerValue(raw.asString()));
                headers.put(name, new FixtureRequest.LiteralHeader(raw.asString()));
            } else {
                String ref = text(raw, "secretRef");
                require(raw.size() == 1 && SECRET.matcher(ref).matches());
                headers.put(name, new FixtureRequest.SecretReference(ref));
            }
        }

        JsonNode body = value.get("body");
        if (body != null) {
            require(Set.of(FixtureRequest.Method.POST, FixtureRequest.Method.PUT, FixtureRequest.Method.PATCH)
                    .contains(method));
            if (headers.get("content-type") instanceof FixtureRequest.LiteralHeader type) {
                require(ResponseRedactor.jsonMediaType(ResponseRedactor.baseMediaType(type.value())));
            }
        }
        return new FixtureRequest(method, text(value, "path"), query, headers, body);
    }

    private static ComparisonPolicy policy(JsonNode node) {
        require(node.isObject() || node.isMissingNode());
        List<String> ignored = pointers(node.path("ignoredPaths"), false);
        JsonNode numeric = node.path("numericTolerance");
        require(numeric.isMissingNode() || numeric.isNumber());
        BigDecimal tolerance = numeric.isMissingNode() ? BigDecimal.ZERO : numeric.decimalValue();
        require(tolerance.signum() >= 0);
        var rules = new ArrayList<ComparisonPolicy.ArrayPolicy>();
        Set<String> used = new HashSet<>();
        JsonNode rawRules = node.path("arrayPolicies");
        require(rawRules.isMissingNode() || rawRules.isArray());
        for (JsonNode rule : rawRules) {
            require(rule.path("pointer").isTextual());
            String path = rule.path("pointer").asString();
            pointer(path, false);
            require(used.add(path) && ignored.stream().noneMatch(ignore -> Pointers.covers(ignore, path)));
            var order = ComparisonPolicy.ArrayOrder.valueOf(text(rule, "order"));
            String key = null;
            if (order == ComparisonPolicy.ArrayOrder.KEYED) {
                key = text(rule, "keyPointer");
                pointer(key, true);
            } else {
                require(!rule.has("keyPointer"));
            }
            rules.add(new ComparisonPolicy.ArrayPolicy(path, order, key));
        }
        for (var rule : rules) {
            if (rule.order() != ComparisonPolicy.ArrayOrder.STRICT) {
                require(ignored.stream().noneMatch(ignore -> Pointers.covers(rule.pointer(), ignore))
                        && rules.stream().noneMatch(other -> other != rule
                        && Pointers.covers(rule.pointer(), other.pointer())));
            }
        }
        var severity = ComparisonPolicy.ValueSeverity.valueOf(node.has("valueSeverity")
                ? text(node, "valueSeverity") : "WARNING");
        return new ComparisonPolicy(headers(node.path("comparedHeaders")), ignored, tolerance, rules, severity);
    }

    private static Observation observation(JsonNode node, ComparisonPolicy policy, Set<String> removed) {
        var state = Observation.BodyState.valueOf(text(node, "bodyState"));
        require((state == Observation.BodyState.JSON) == node.has("body"));
        var headers = new TreeMap<String, List<String>>();
        for (var entry : object(node, "headers").properties()) {
            String header = header(entry.getKey());
            require(header.equals(entry.getKey()) && !removed.contains(header)
                    && (header.equals("content-type") || policy.comparedHeaders().contains(header)));
            List<String> values = strings(entry.getValue());
            require(!values.isEmpty() && values.stream().allMatch(TargetRequest::headerValue));
            if (header.equals("content-type")) {
                require(values.size() == 1 && values.getFirst().equals(ResponseRedactor.baseMediaType(values.getFirst())));
            }
            headers.put(header, values);
        }
        List<String> paths = pointers(node.path("redactedPaths"), false);
        if (state == Observation.BodyState.JSON) {
            require(paths.stream().allMatch(path -> !path.isEmpty() && node.path("body").at(path).isMissingNode()));
        } else {
            require(paths.equals(state == Observation.BodyState.REDACTED ? List.of("") : List.of()));
        }
        List<String> hiddenHeaders = headers(node.path("redactedHeaders"));
        require(removed.containsAll(hiddenHeaders));
        JsonNode elapsed = node.path("elapsedMs");
        require(elapsed.isIntegralNumber() && elapsed.canConvertToLong() && elapsed.asLong() >= 0);
        return new Observation(number(node, "status", 100, 599), headers, state, node.get("body"),
                elapsed.asLong(), paths, hiddenHeaders);
    }

    static ObjectNode testbed(JsonNode source) {
        var safe = AgentJson.MAPPER.createObjectNode();
        if (source.isMissingNode()) {
            return safe;
        }
        require(source.isObject());
        for (String field : List.of("seedVersion", "dependencyVersion", "settingsVersion")) {
            if (source.has(field)) {
                String version = text(source, field);
                require(version.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}"));
                safe.put(field, version);
            }
        }
        if (source.has("concurrency")) {
            safe.put("concurrency", number(source, "concurrency", 1, 10));
        }
        for (String field : List.of("isolationConfirmed", "resetConfirmed")) {
            if (source.has(field)) {
                safe.put(field, flag(source, field));
            }
        }
        return safe;
    }

    static boolean equivalent(JsonNode left, JsonNode right) {
        for (String field : List.of("seedVersion", "dependencyVersion", "settingsVersion", "concurrency")) {
            if (!left.has(field) || !left.path(field).equals(right.path(field))) {
                return false;
            }
        }
        return true;
    }

    static boolean isolated(JsonNode testbed) {
        return testbed.path("isolationConfirmed").asBoolean(false) && testbed.path("resetConfirmed").asBoolean(false);
    }

    static String header(String name) {
        require(name.length() <= 128 && HEADER.matcher(name).matches());
        return name.toLowerCase(Locale.ROOT);
    }

    private static List<String> headers(JsonNode node) {
        return unique(strings(node).stream().map(LocalTask::header).toList());
    }

    private static List<String> pointers(JsonNode node, boolean nonempty) {
        List<String> values = unique(strings(node));
        values.forEach(value -> pointer(value, nonempty));
        return values;
    }

    private static void pointer(String value, boolean nonempty) {
        require(Pointers.valid(value) && (!nonempty || !value.isEmpty()) && !value.contains("*")
                && value.length() <= 2048);
    }

    private static List<String> unique(List<String> values) {
        require(new HashSet<>(values).size() == values.size());
        return values;
    }

    private static List<String> strings(JsonNode node) {
        require(node.isMissingNode() || node.isArray());
        var output = new ArrayList<String>();
        for (JsonNode item : node) {
            require(item.isTextual());
            output.add(item.asString());
        }
        return List.copyOf(output);
    }

    static JsonNode object(JsonNode node, String name) {
        require(node.path(name).isObject());
        return node.path(name);
    }

    static String text(JsonNode node, String name) {
        JsonNode value = node.path(name);
        require(value.isTextual() && !value.asString().isBlank());
        return value.asString();
    }

    static boolean flag(JsonNode node, String name) {
        require(node.path(name).isBoolean());
        return node.path(name).asBoolean();
    }

    static int number(JsonNode node, String name, int min, int max) {
        JsonNode value = node.path(name);
        require(value.isIntegralNumber() && value.canConvertToInt() && value.asInt() >= min && value.asInt() <= max);
        return value.asInt();
    }

    private static int optionalLimit(JsonNode node, String name, int limit) {
        return node.hasNonNull(name) ? Math.min(number(node, name, 1, Integer.MAX_VALUE), limit) : limit;
    }

    static void require(boolean passed) {
        if (!passed) {
            throw new IllegalArgumentException();
        }
    }
}
