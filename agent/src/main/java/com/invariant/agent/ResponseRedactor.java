package com.invariant.agent;

import static com.invariant.agent.AgentFailure.Code.REDACTION_FAILED;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

import com.invariant.comparison.Observation;
import com.invariant.comparison.Pointers;
import org.apache.hc.core5.http.Header;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

final class ResponseRedactor {
    private static final Pattern MEDIA_TYPE = Pattern.compile("[a-z0-9!#$&^_.+-]+/[a-z0-9!#$&^_.+-]+");

    private ResponseRedactor() {}

    static Observation sanitize(LocalTask task, int status, Header[] raw, byte[] bytes, boolean truncated,
                                 boolean unsupportedEncoding, long elapsed) {
        var headers = new TreeMap<String, List<String>>();
        var removedHeaders = new TreeSet<String>();
        String media = null;
        int contentTypes = 0;
        for (Header header : raw) {
            String name = header.getName().toLowerCase(Locale.ROOT);
            if (task.removedHeaders().contains(name)) {
                removedHeaders.add(name);
            } else if (name.equals("content-type")) {
                contentTypes++;
                media = baseMediaType(header.getValue());
            } else if (task.policy().comparedHeaders().contains(name)) {
                String value = header.getValue().replaceAll("^[ \t]+|[ \t]+$", "");
                if (!TargetRequest.headerValue(value)) {
                    throw new AgentFailure(REDACTION_FAILED);
                }
                headers.computeIfAbsent(name, ignored -> new ArrayList<>()).add(value);
            }
        }
        if (contentTypes != 1) {
            media = null;
        }
        if (media != null) {
            headers.put("content-type", List.of(media));
        }
        var paths = new ArrayList<String>();
        Observation.BodyState state;
        JsonNode body = null;
        if (truncated) {
            state = Observation.BodyState.TRUNCATED;
        } else if (bytes.length == 0) {
            state = Observation.BodyState.EMPTY;
        } else if (unsupportedEncoding || !jsonMediaType(media)) {
            state = Observation.BodyState.UNSUPPORTED_CONTENT_TYPE;
        } else {
            try {
                body = AgentJson.read(bytes);
            } catch (RuntimeException error) {
                // Parser exceptions may quote raw response values.
            }
            if (body == null) {
                state = Observation.BodyState.INVALID_JSON;
            } else {
                body = redact(body, task.removedPaths(), paths);
                state = body == null ? Observation.BodyState.REDACTED : Observation.BodyState.JSON;
            }
        }
        paths.sort(String::compareTo);
        return new Observation(status, headers, state, body, elapsed, paths, List.copyOf(removedHeaders));
    }

    private static JsonNode redact(JsonNode original, List<String> rules, List<String> removed) {
        JsonNode copy = original.deepCopy();
        // Resolve every rule against the original tree. Evaluate ancestors first to avoid shifting or
        // reporting paths whose contents were already removed.
        for (String path : rules.stream().sorted(Comparator.comparingInt(String::length)
                .thenComparing(Comparator.naturalOrder())).toList()) {
            if (removed.stream().anyMatch(parent -> Pointers.covers(parent, path)) || original.at(path).isMissingNode()) {
                continue;
            }
            removed.add(path);
            if (path.isEmpty()) {
                return null;
            }
            int slash = path.lastIndexOf('/');
            JsonNode parent = copy.at(path.substring(0, slash));
            if (!(parent instanceof ObjectNode object)) {
                throw new AgentFailure(REDACTION_FAILED);
            }
            object.remove(path.substring(slash + 1).replace("~1", "/").replace("~0", "~"));
        }
        return copy;
    }

    static String baseMediaType(String value) {
        String media = value.split(";", 2)[0].strip().toLowerCase(Locale.ROOT);
        return media.length() <= 128 && MEDIA_TYPE.matcher(media).matches() ? media : null;
    }

    static boolean jsonMediaType(String value) {
        return value != null && (value.equals("application/json") || value.endsWith("+json"));
    }

    static void checkEnvelope(JsonNode node, Set<String> secrets) {
        if (secrets.isEmpty()) {
            return;
        }
        // Scan decoded strings and keys so JSON escaping cannot hide an echoed credential.
        if (node.isTextual() || node.isNumber() || node.isBoolean()) {
            checkText(node.asString(), secrets);
        } else if (node.isObject()) {
            for (var property : node.properties()) {
                checkText(property.getKey(), secrets);
                checkEnvelope(property.getValue(), secrets);
            }
        } else if (node.isArray()) {
            node.forEach(child -> checkEnvelope(child, secrets));
        }
    }

    private static void checkText(String value, Set<String> secrets) {
        if (secrets.stream().anyMatch(value::contains)) {
            throw new AgentFailure(REDACTION_FAILED);
        }
    }
}
