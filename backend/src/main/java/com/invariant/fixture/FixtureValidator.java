package com.invariant.fixture;

import java.math.BigDecimal;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

import com.invariant.api.ApiError;
import com.invariant.api.ApiInput;
import com.invariant.fixture.FixtureRequest.Method;

import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/** Normalizes fixture authoring input independently of the endpoint or database write. */
@Component
public class FixtureValidator {
    private static final Pattern HEADER = Pattern.compile("[!#$%&'*+.^_`|~0-9A-Za-z-]+");
    private static final Pattern SECRET = Pattern.compile("[A-Za-z_][A-Za-z0-9_.-]*");
    private static final Pattern AMBIGUOUS_PATH_ESCAPE = Pattern.compile("(?i)%(?:2f|5c|25|3f|23)");
    private static final Set<String> MANAGED_HEADERS = Set.of("host", "content-length", "connection", "transfer-encoding",
            "expect", "upgrade", "trailer", "keep-alive", "te", "proxy-connection");
    private static final Set<String> CREDENTIAL_HEADERS = Set.of("authorization", "proxy-authorization", "cookie",
            "set-cookie", "x-api-key");
    private static final Set<String> BODY_METHODS = Set.of("POST", "PUT", "PATCH");
    private static final JsonNodeFactory JSON = JsonNodeFactory.instance;

    public ObjectNode normalize(JsonNode input) {
        ApiInput.object(input, "", "name", "request", "schema", "policy", "mandatory");
        ObjectNode candidate = JSON.objectNode();
        candidate.put("name", ApiInput.text(input.path("name"), "/name", true).strip());
        candidate.set("request", request(input.path("request")));
        if (input.has("schema")) {
            JsonNode schema = canonicalJson(input.path("schema"), "/schema", 0);
            FixtureSchema.validate(schema);
            candidate.set("schema", schema);
        }
        candidate.set("policy", normalizePolicy(input.path("policy")));
        candidate.put("mandatory", !input.has("mandatory") || ApiInput.flag(input.path("mandatory"), "/mandatory"));
        return candidate;
    }

    public void validateForProject(JsonNode fixture, boolean mutationsEnabled, Set<String> removedHeaders) {
        if (!mutationsEnabled && isMutation(fixture.path("request").path("method").asString())) {
            throw ApiError.invalid("/request/method", "MUTATIONS_DISABLED");
        }
        JsonNode headers = fixture.path("request").path("headers");
        for (JsonNode header : fixture.path("policy").path("comparedHeaders")) {
            String name = header.asString();
            if (removedHeaders.contains(name) || headers.path(name).has("secretRef")) {
                throw ApiError.invalid("/policy/comparedHeaders", "REDACTED_HEADER_COMPARISON");
            }
        }
    }

    static boolean isMutation(String method) {
        return BODY_METHODS.contains(method) || method.equals("DELETE");
    }

    static String nameKey(String name) {
        return name.strip().toLowerCase(Locale.ROOT);
    }

    private static ObjectNode request(JsonNode input) {
        ApiInput.object(input, "/request", "method", "path", "query", "headers", "body");
        ObjectNode request = JSON.objectNode();
        String method = input.has("method") ? ApiInput.text(input.path("method"), "/request/method", true) : "GET";
        try {
            Method.valueOf(method);
        } catch (IllegalArgumentException error) {
            throw ApiError.invalid("/request/method", "UNSUPPORTED_METHOD");
        }
        request.put("method", method);
        request.put("path", path(input.path("path")));
        request.set("query", query(input.path("query")));
        ObjectNode headers = headers(input.path("headers"));
        request.set("headers", headers);
        if (input.has("body")) {
            if (!BODY_METHODS.contains(method)) {
                throw ApiError.invalid("/request/body", "BODY_NOT_ALLOWED");
            }
            if (headers.has("content-type") && !isJsonMediaType(headers.path("content-type").asString())) {
                throw ApiError.invalid("/request/headers/content-type", "JSON_CONTENT_TYPE_REQUIRED");
            }
            request.set("body", canonicalJson(input.path("body"), "/request/body", 0));
        }
        return request;
    }

    private static boolean isJsonMediaType(String value) {
        MediaType type = MediaType.parseMediaType(value);
        return !type.isWildcardType() && !type.isWildcardSubtype()
                && (type.getSubtype().endsWith("+json") || MediaType.APPLICATION_JSON.includes(type));
    }

    private static String path(JsonNode node) {
        String value = ApiInput.text(node, "/request/path", true);
        try {
            URI uri = URI.create(value);
            String decoded = uri.getPath();
            if (!value.startsWith("/") || value.startsWith("//") || uri.getRawAuthority() != null
                    || uri.getRawQuery() != null || uri.getRawFragment() != null || decoded == null
                    || AMBIGUOUS_PATH_ESCAPE.matcher(value).find()
                    || decoded.codePoints().anyMatch(c -> c == '\\' || Character.isISOControl(c) || c == 0xfffd)) {
                throw ApiError.invalid("/request/path", "RELATIVE_PATH_REQUIRED");
            }
            for (String segment : decoded.split("/")) {
                // Some HTTP servers strip matrix parameters before resolving dot segments.
                String name = segment.split(";", 2)[0];
                if (name.equals(".") || name.equals("..")) {
                    throw ApiError.invalid("/request/path", "DOT_SEGMENT_NOT_ALLOWED");
                }
            }
            return uri.toASCIIString();
        } catch (IllegalArgumentException error) {
            throw ApiError.invalid("/request/path", "RELATIVE_PATH_REQUIRED");
        }
    }

    private static ArrayNode query(JsonNode node) {
        ArrayNode result = JSON.arrayNode();
        if (node.isMissingNode()) {
            return result;
        }
        if (!node.isArray()) {
            throw ApiError.invalid("/request/query", "ARRAY_REQUIRED");
        }
        for (JsonNode pair : node) {
            String path = "/request/query/" + result.size();
            ApiInput.object(pair, path, "name", "value");
            result.add(JSON.objectNode()
                    .put("name", ApiInput.text(pair.path("name"), path + "/name", true))
                    .put("value", ApiInput.text(pair.path("value"), path + "/value", false)));
        }
        return result;
    }

    private static ObjectNode headers(JsonNode node) {
        ObjectNode result = JSON.objectNode();
        if (node.isMissingNode()) {
            return result;
        }
        String path = "/request/headers";
        if (!node.isObject()) {
            throw ApiError.invalid(path, "OBJECT_REQUIRED");
        }
        Map<String, JsonNode> sorted = new TreeMap<>();
        for (var entry : node.properties()) {
            String name = headerName(entry.getKey(), path);
            JsonNode value = entry.getValue();
            if (MANAGED_HEADERS.contains(name)) {
                throw ApiError.invalid(path, "TRANSPORT_MANAGED_HEADER");
            }
            if (sorted.containsKey(name)) {
                throw ApiError.invalid(path, "DUPLICATE_HEADER");
            }
            if (value.isTextual()) {
                if (CREDENTIAL_HEADERS.contains(name)) {
                    throw ApiError.invalid(path, "SECRET_REFERENCE_REQUIRED");
                }
                String text = value.asString();
                if (text.codePoints().anyMatch(c -> c != '\t' && Character.isISOControl(c))) {
                    throw ApiError.invalid(path, "INVALID_HEADER_VALUE");
                }
                if (name.equals("content-type")) {
                    try {
                        MediaType type = MediaType.parseMediaType(text);
                        if (type.isWildcardType() || type.isWildcardSubtype()) {
                            throw ApiError.invalid(path + "/content-type", "INVALID_MEDIA_TYPE");
                        }
                    } catch (IllegalArgumentException error) {
                        throw ApiError.invalid(path + "/content-type", "INVALID_MEDIA_TYPE");
                    }
                }
                sorted.put(name, value);
            } else {
                ApiInput.object(value, path, "secretRef");
                String reference = ApiInput.text(value.path("secretRef"), path + "/secretRef", true);
                if (name.equals("content-type") || !SECRET.matcher(reference).matches()) {
                    throw ApiError.invalid(path, "INVALID_SECRET_REFERENCE");
                }
                sorted.put(name, JSON.objectNode().put("secretRef", reference));
            }
        }
        sorted.forEach(result::set);
        return result;
    }

    private static String headerName(String value, String path) {
        if (!HEADER.matcher(value).matches()) {
            throw ApiError.invalid(path, "INVALID_HEADER_NAME");
        }
        return value.toLowerCase(Locale.ROOT);
    }

    public static ObjectNode normalizePolicy(JsonNode input) {
        if (input.isMissingNode()) {
            input = JSON.objectNode();
        }
        ApiInput.object(input, "/policy", "comparedHeaders", "ignoredPaths", "numericTolerance", "arrayPolicies", "valueSeverity");
        List<String> compared = new ArrayList<>();
        if (input.has("comparedHeaders")) {
            for (String header : ApiInput.strings(input.path("comparedHeaders"), "/policy/comparedHeaders")) {
                String name = headerName(header.strip(), "/policy/comparedHeaders");
                if (CREDENTIAL_HEADERS.contains(name)) {
                    throw ApiError.invalid("/policy/comparedHeaders", "REDACTED_HEADER_COMPARISON");
                }
                compared.add(name);
            }
        }
        List<String> ignored = pointers(input.path("ignoredPaths"));
        ObjectNode result = JSON.objectNode();
        result.set("comparedHeaders", sortedStrings(compared, "/policy/comparedHeaders"));
        result.set("ignoredPaths", sortedStrings(ignored, "/policy/ignoredPaths"));
        JsonNode tolerance = input.path("numericTolerance");
        if (input.has("numericTolerance") && (!tolerance.isNumber() || tolerance.decimalValue().signum() < 0)) {
            throw ApiError.invalid("/policy/numericTolerance", "NONNEGATIVE_NUMBER_REQUIRED");
        }
        result.set("numericTolerance", tolerance.isMissingNode() ? JSON.numberNode(0)
                : canonicalJson(tolerance, "/policy/numericTolerance", 0));
        result.set("arrayPolicies", arrayPolicies(input.path("arrayPolicies"), ignored));
        String severity = input.has("valueSeverity")
                ? ApiInput.text(input.path("valueSeverity"), "/policy/valueSeverity", true) : "WARNING";
        if (!Set.of("WARNING", "BREAKING").contains(severity)) {
            throw ApiError.invalid("/policy/valueSeverity", "INVALID_VALUE_SEVERITY");
        }
        return result.put("valueSeverity", severity);
    }

    private static List<String> pointers(JsonNode node) {
        List<String> ignored = new ArrayList<>();
        if (node.isMissingNode()) {
            return ignored;
        }
        if (!node.isArray()) {
            throw ApiError.invalid("/policy/ignoredPaths", "ARRAY_REQUIRED");
        }
        for (JsonNode element : node) {
            ignored.add(pointer(element, "/policy/ignoredPaths/" + ignored.size(), false));
        }
        return ignored;
    }

    private static String pointer(JsonNode node, String path, boolean nonempty) {
        String pointer = ApiInput.text(node, path, false);
        if ((nonempty && pointer.isEmpty()) || !isPointer(pointer) || pointer.indexOf('*') >= 0) {
            throw ApiError.invalid(path, "INVALID_JSON_POINTER");
        }
        return pointer;
    }

    static boolean isPointer(String value) {
        if (!value.isEmpty() && value.charAt(0) != '/') {
            return false;
        }
        // Scan once so long user-provided pointers do not use a recursive regex.
        for (int index = 0; index < value.length(); index++) {
            if (value.charAt(index) == '~' && (++index == value.length()
                    || (value.charAt(index) != '0' && value.charAt(index) != '1'))) {
                return false;
            }
        }
        return true;
    }

    private static ArrayNode sortedStrings(List<String> values, String path) {
        if (new HashSet<>(values).size() != values.size()) {
            throw ApiError.invalid(path, "DUPLICATE_VALUE");
        }
        ArrayNode result = JSON.arrayNode();
        values.stream().sorted().forEach(result::add);
        return result;
    }

    private static ArrayNode arrayPolicies(JsonNode node, List<String> ignored) {
        ArrayNode result = JSON.arrayNode();
        if (node.isMissingNode()) {
            return result;
        }
        if (!node.isArray() || node.size() > 128) {
            throw ApiError.invalid("/policy/arrayPolicies", "ARRAY_POLICY_LIMIT");
        }
        Map<String, ObjectNode> rules = new TreeMap<>();
        for (int index = 0; index < node.size(); index++) {
            String path = "/policy/arrayPolicies/" + index;
            JsonNode rule = ApiInput.object(node.get(index), path, "pointer", "order", "keyPointer");
            String arrayPointer = pointer(rule.path("pointer"), path + "/pointer", false);
            String order = ApiInput.text(rule.path("order"), path + "/order", true);
            if (!Set.of("STRICT", "UNORDERED", "KEYED").contains(order)) {
                throw ApiError.invalid(path + "/order", "INVALID_ARRAY_ORDER");
            }
            ObjectNode normalized = JSON.objectNode().put("pointer", arrayPointer).put("order", order);
            if (order.equals("KEYED")) {
                normalized.put("keyPointer", pointer(rule.path("keyPointer"), path + "/keyPointer", true));
            } else if (rule.has("keyPointer")) {
                throw ApiError.invalid(path + "/keyPointer", "UNEXPECTED_KEY_POINTER");
            }
            if (rules.putIfAbsent(arrayPointer, normalized) != null) {
                throw ApiError.invalid(path + "/pointer", "DUPLICATE_ARRAY_POLICY");
            }
        }

        // An index below a reordered array cannot reliably name the same item across versions.
        for (var rule : rules.entrySet()) {
            String location = rule.getKey();
            boolean unordered = !rule.getValue().path("order").asString().equals("STRICT");
            if (ignored.stream().anyMatch(path -> path.equals(location) || descendant(path, location)
                    || (unordered && descendant(location, path)))
                    || (unordered && rules.keySet().stream().anyMatch(path -> descendant(location, path)))) {
                throw ApiError.invalid("/policy/arrayPolicies", "CONFLICTING_POINTER_POLICIES");
            }
            result.add(rule.getValue());
        }
        return result;
    }

    private static boolean descendant(String parent, String child) {
        return child.startsWith(parent + "/");
    }

    private static JsonNode canonicalJson(JsonNode node, String path, int depth) {
        if (depth > 64) {
            throw ApiError.invalid(path, "JSON_NESTING_LIMIT");
        }
        if (node.isObject()) {
            ObjectNode result = JSON.objectNode();
            for (String key : node.propertyNames().stream().sorted().toList()) {
                requirePostgresText(key, path);
                result.set(key, canonicalJson(node.get(key), path, depth + 1));
            }
            return result;
        }
        if (node.isArray()) {
            ArrayNode result = JSON.arrayNode();
            for (JsonNode entry : node) {
                result.add(canonicalJson(entry, path, depth + 1));
            }
            return result;
        }
        if (node.isNumber()) {
            BigDecimal value = node.decimalValue().stripTrailingZeros();
            // Keep numeric values representable by PostgreSQL JSONB.
            if (value.scale() > 16383 || (long) value.precision() - value.scale() > 131072) {
                throw ApiError.invalid(path, "NUMBER_OUT_OF_RANGE");
            }
            return JSON.numberNode(value);
        }
        if (node.isTextual()) {
            requirePostgresText(node.asString(), path);
        }
        return node;
    }

    private static void requirePostgresText(String value, String path) {
        if (value.codePoints().anyMatch(c -> c == 0 || c >= 0xd800 && c <= 0xdfff)) {
            throw ApiError.invalid(path, "INVALID_JSON_STRING");
        }
    }
}
