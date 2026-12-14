package com.invariant.comparison;

import static com.invariant.comparison.Finding.Severity.BREAKING;
import static com.invariant.comparison.Finding.Severity.INCONCLUSIVE;
import static com.invariant.comparison.Observation.BodyState.EMPTY;
import static com.invariant.comparison.Observation.BodyState.JSON;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

import com.networknt.schema.Schema;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;

/** Compares sanitized observations. A null reference selects capture checks. */
public final class DeterministicComparator {
    public static final String VERSION = "1";
    private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

    private DeterministicComparator() {}

    public record Evaluation(List<Finding> findings, boolean evidenceComplete) {}

    public static Evaluation evaluate(Observation reference, Observation candidate, ComparisonPolicy policy,
                                      Schema schema, boolean inferred, boolean testbedComparable) {
        var check = new Check(policy);
        if (!testbedComparable) {
            check.add("TESTBED_NOT_COMPARABLE", INCONCLUSIVE, "", "Testbed conditions are missing or differ.");
        }
        if (reference != null) {
            check.metadata(reference, candidate);
        }
        boolean usableReference = reference == null || check.bodyEvidence(reference, false);
        boolean usableCandidate = check.bodyEvidence(candidate, reference != null && completeBody(reference));
        boolean candidateMasked = candidate.redactedPaths().stream().anyMatch(path -> !check.ignored(path));

        // Redaction cannot prove a failed schema assertion on an obscured document.
        if (schema != null && !candidateMasked && (candidate.bodyState() == JSON || candidate.bodyState() == EMPTY)) {
            if (candidate.bodyState() == EMPTY) {
                check.add("SCHEMA_VIOLATION", BREAKING, "", "Expected a JSON document for the response schema.");
            } else {
                for (var error : schema.validate(candidate.body())) {
                    String path = error.getInstanceLocation().toString();
                    if ("required".equals(error.getKeyword())) {
                        path = Pointers.child(path, error.getProperty());
                        check.requiredFailures.add(path);
                    }
                    check.schemaFailures.add(path);
                    check.add("SCHEMA_VIOLATION", BREAKING, path, "Response violates the pinned schema (" +
                            error.getKeyword() + ").");
                }
            }
        }

        if (schema != null && candidate.bodyState() == Observation.BodyState.REDACTED && !candidateMasked) {
            check.add("REDACTED_EVIDENCE", INCONCLUSIVE, "", "Schema validation needs the removed JSON document.");
        }
        if (reference == null && completeBody(candidate)) {
            check.captureArrays(candidate);
        }
        if (reference != null && usableCandidate && usableReference) {
            if (reference.bodyState() != candidate.bodyState()) {
                check.add("BODY_STATE_CHANGED", BREAKING, "", "A complete response changed between JSON and empty.");
            } else if (candidate.bodyState() == JSON) {
                check.compare(reference.body(), candidate.body(), "", "", reference.redactedPaths(),
                        candidate.redactedPaths(), inferred && schema == null);
            }
        }
        List<Finding> ordered = check.findings.stream().distinct().sorted(Comparator
                .comparing(Finding::ruleId).thenComparing(Finding::pointer)
                .thenComparing(Finding::reason).thenComparing(Finding::severity)
                .thenComparing(f -> Objects.toString(f.expected(), ""))
                .thenComparing(f -> Objects.toString(f.actual(), ""))).toList();
        boolean bodyAvailable = (usableCandidate || check.intentionallyOmitted(candidate) && schema == null)
                && (usableReference || check.intentionallyOmitted(reference) && schema == null);
        boolean complete = bodyAvailable && ordered.stream().noneMatch(f -> f.severity() == INCONCLUSIVE
                || (reference == null && f.severity() == BREAKING));
        return new Evaluation(ordered, complete);
    }

    private static boolean completeBody(Observation value) {
        return value.bodyState() == JSON || value.bodyState() == EMPTY;
    }

    private static boolean wasJson(Observation value) {
        return value.bodyState() == JSON || value.bodyState() == Observation.BodyState.REDACTED;
    }

    private static final class Check {
        final ComparisonPolicy policy;
        final Finding.Severity drift;
        final List<Finding> findings = new ArrayList<>();
        final Map<String, ComparisonPolicy.ArrayPolicy> arrays = new HashMap<>();
        final Set<String> requiredFailures = new HashSet<>();
        final Set<String> schemaFailures = new HashSet<>();

        Check(ComparisonPolicy policy) {
            this.policy = policy;
            this.drift = Finding.Severity.valueOf(policy.valueSeverity().name());
            policy.arrayPolicies().forEach(rule -> arrays.put(rule.pointer(), rule));
        }

        void add(String rule, Finding.Severity severity, String path, String reason) {
            findings.add(new Finding(rule, severity, path, reason, null, null));
        }

        boolean ignored(String path) {
            return policy.ignoredPaths().stream().anyMatch(ignore -> Pointers.covers(ignore, path));
        }

        void metadata(Observation reference, Observation candidate) {
            if (reference.status() != candidate.status()) {
                findings.add(new Finding("HTTP_STATUS_CHANGED", BREAKING, "", "HTTP status changed.",
                        NODES.numberNode(reference.status()), NODES.numberNode(candidate.status())));
            }
            for (String header : policy.comparedHeaders()) {
                if (reference.redactedHeaders().contains(header) || candidate.redactedHeaders().contains(header)) {
                    add("REDACTED_EVIDENCE", INCONCLUSIVE, "", "Selected response header was redacted: " + header);
                } else if (!header.equals("content-type")
                        && !Objects.equals(reference.headers().get(header), candidate.headers().get(header))) {
                    add("RESPONSE_HEADER_CHANGED", BREAKING, "", "Selected response header changed: " + header);
                }
            }
            if (!Objects.equals(reference.headers().get("content-type"), candidate.headers().get("content-type"))
                    && ((wasJson(reference) && wasJson(candidate))
                    || (policy.comparedHeaders().contains("content-type")
                        && !reference.redactedHeaders().contains("content-type")
                        && !candidate.redactedHeaders().contains("content-type")))) {
                add("CONTENT_TYPE_CHANGED", BREAKING, "", "Response media type changed.");
            }
        }

        boolean intentionallyOmitted(Observation value) {
            return value != null && value.bodyState() == Observation.BodyState.REDACTED && ignored("");
        }

        boolean bodyEvidence(Observation value, boolean approvedComplete) {
            value.redactedPaths().stream().filter(path -> !ignored(path)).forEach(path ->
                    add("REDACTED_EVIDENCE", INCONCLUSIVE, path, "Response evidence was removed by policy."));
            switch (value.bodyState()) {
                case JSON, EMPTY -> { return true; }
                case REDACTED -> { return false; }
                case TRUNCATED -> add("BODY_TRUNCATED", INCONCLUSIVE, "", "Response exceeded the evidence limit.");
                case INVALID_JSON -> add("INVALID_JSON", approvedComplete ? BREAKING : INCONCLUSIVE, "",
                        "Response could not be parsed as JSON.");
                case UNSUPPORTED_CONTENT_TYPE -> add("UNSUPPORTED_CONTENT_TYPE",
                        approvedComplete ? BREAKING : INCONCLUSIVE, "", "Response media type is unsupported.");
            }
            return false;
        }

        void captureArrays(Observation candidate) {
            for (var rule : policy.arrayPolicies()) {
                JsonNode value = candidate.body() == null ? null : candidate.body().at(rule.pointer());
                if (value == null || !value.isArray()) {
                    add("ARRAY_POLICY_TARGET_INVALID", INCONCLUSIVE, rule.pointer(),
                            "Array override needs an array at this pointer.");
                } else if (rule.order() == ComparisonPolicy.ArrayOrder.KEYED && !keyed(value, rule).valid()) {
                    invalidKeys(rule.pointer());
                }
            }
        }

        void compare(JsonNode before, JsonNode after, String oldPath, String path,
                     List<String> oldMasks, List<String> newMasks, boolean inferred) {
            if (ignored(path) || ignored(oldPath) || masked(oldMasks, oldPath) || masked(newMasks, path)) {
                return;
            }
            if (before == null) {
                if (schemaFailures.stream().noneMatch(failure ->
                        Pointers.covers(failure, path) || Pointers.covers(path, failure))) {
                    add("OPTIONAL_FIELD_ADDED", Finding.Severity.INFO, path, "Optional response field added.");
                }
            } else if (after == null) {
                if (!requiredFailures.contains(path)) {
                    add("FIELD_REMOVED", drift, path, "Response field removed.");
                }
            } else if (before.isObject() && after.isObject()) {
                Set<String> names = new TreeSet<>();
                before.propertyNames().forEach(names::add);
                after.propertyNames().forEach(names::add);
                for (String name : names) {
                    compare(before.get(name), after.get(name), Pointers.child(oldPath, name),
                            Pointers.child(path, name), oldMasks, newMasks, inferred);
                }
            } else if (before.isArray() && after.isArray()) {
                compareArrays(before, after, oldPath, path, oldMasks, newMasks, inferred);
            } else if (before.isNumber() && after.isNumber()) {
                if (before.decimalValue().subtract(after.decimalValue()).abs().compareTo(policy.numericTolerance()) > 0) {
                    changed(before, after, path, false);
                }
            } else if (!before.equals(after)) {
                changed(before, after, path, inferred && !before.isNull() && !after.isNull()
                        && before.getNodeType() != after.getNodeType());
            }
        }

        void changed(JsonNode before, JsonNode after, String path, boolean kindChanged) {
            // Container values could include ignored descendants. The observation still carries the sanitized tree.
            findings.add(new Finding(kindChanged ? "OBSERVED_TYPE_CHANGED" : "VALUE_CHANGED",
                    kindChanged ? BREAKING : drift, path,
                    kindChanged ? "Observed JSON kind changed." : "Response value changed.",
                    detail(before), detail(after)));
        }

        JsonNode detail(JsonNode value) {
            return value.isArray() || value.isObject() || (value.isTextual() && value.asString().length() > 256)
                    ? null : value;
        }

        void compareArrays(JsonNode before, JsonNode after, String oldPath, String path,
                           List<String> oldMasks, List<String> newMasks, boolean inferred) {
            ComparisonPolicy.ArrayPolicy rule = arrays.get(path);
            if (rule == null || rule.order() == ComparisonPolicy.ArrayOrder.STRICT) {
                int paired = Math.min(before.size(), after.size());
                int length = Math.max(before.size(), after.size());
                for (int i = paired; i < length; i++) {
                    if (!ignored(path + "/" + i) && !ignored(oldPath + "/" + i)) {
                        membership(path);
                        break;
                    }
                }
                for (int i = 0; i < paired; i++) {
                    compare(before.get(i), after.get(i), oldPath + "/" + i, path + "/" + i,
                            oldMasks, newMasks, inferred);
                }
            } else if (rule.order() == ComparisonPolicy.ArrayOrder.UNORDERED) {
                if (!redactedBelow(oldMasks, oldPath) && !redactedBelow(newMasks, path)
                        && !multiset(before).equals(multiset(after))) {
                    membership(path);
                }
            } else {
                Keyed old = keyed(before, rule);
                Keyed now = keyed(after, rule);
                if (!old.valid() || !now.valid()) {
                    invalidKeys(path);
                } else if (!old.indices().keySet().equals(now.indices().keySet())) {
                    old.indices().forEach((identity, index) -> {
                        if (!now.indices().containsKey(identity)) {
                            membership(oldPath + "/" + index);
                        }
                    });
                    now.indices().forEach((identity, index) -> {
                        if (!old.indices().containsKey(identity)) {
                            membership(path + "/" + index);
                        }
                    });
                }
                old.indices().forEach((identity, index) -> {
                    Integer other = now.indices().get(identity);
                    if (other != null) {
                        compare(before.get(index), after.get(other), oldPath + "/" + index, path + "/" + other,
                                oldMasks, newMasks, inferred);
                    }
                });
            }
        }

        void membership(String path) {
            add("ARRAY_MEMBERSHIP_CHANGED", drift, path, "Array membership or length changed.");
        }

        void invalidKeys(String path) {
            add("ARRAY_KEY_INVALID", INCONCLUSIVE, path, "Array keys must be present, unique strings or integers.");
        }
    }

    private static boolean masked(List<String> masks, String path) {
        return masks.stream().anyMatch(mask -> Pointers.covers(mask, path));
    }

    private static boolean redactedBelow(List<String> masks, String path) {
        return masks.stream().anyMatch(mask -> Pointers.covers(path, mask));
    }

    private record Keyed(Map<Object, Integer> indices, boolean valid) {}

    private static Keyed keyed(JsonNode array, ComparisonPolicy.ArrayPolicy rule) {
        Map<Object, Integer> indices = new HashMap<>();
        Set<Object> duplicates = new HashSet<>();
        boolean valid = true;
        for (int i = 0; i < array.size(); i++) {
            JsonNode item = array.get(i);
            JsonNode key = item.at(rule.keyPointer());
            Object identity = null;
            if (item.isObject() && key.isTextual()) {
                identity = key.asString();
            } else if (item.isObject() && key.isNumber() && key.decimalValue().stripTrailingZeros().scale() <= 0) {
                identity = key.decimalValue().toBigIntegerExact();
            }
            if (identity == null || indices.putIfAbsent(identity, i) != null) {
                valid = false;
                if (identity != null) {
                    duplicates.add(identity);
                }
            }
        }
        duplicates.forEach(indices::remove);
        return new Keyed(indices, valid);
    }

    private static Map<JsonNode, Integer> multiset(JsonNode array) {
        Map<JsonNode, Integer> counts = new HashMap<>();
        array.forEach(item -> counts.merge(canonical(item), 1, Integer::sum));
        return counts;
    }

    /** Normalize numbers while retaining nested array order. Jackson object equality is order independent. */
    private static JsonNode canonical(JsonNode node) {
        if (node.isNumber()) {
            return NODES.numberNode(node.decimalValue().stripTrailingZeros());
        }
        if (node.isArray()) {
            var array = NODES.arrayNode();
            node.forEach(value -> array.add(canonical(value)));
            return array;
        }
        if (node.isObject()) {
            var object = NODES.objectNode();
            node.properties().forEach(field -> object.set(field.getKey(), canonical(field.getValue())));
            return object;
        }
        return node;
    }
}
