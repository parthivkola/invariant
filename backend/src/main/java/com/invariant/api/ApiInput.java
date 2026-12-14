package com.invariant.api;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;

import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

public final class ApiInput {
    private static final int MAX_BODY_BYTES = 64 * 1024;
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .build();

    private ApiInput() {}

    public static JsonNode body(HttpServletRequest request) throws IOException {
        return body(request, MAX_BODY_BYTES);
    }

    public static JsonNode body(HttpServletRequest request, int limit) throws IOException {
        if (request.getContentLengthLong() > limit) {
            throw tooLarge(limit);
        }
        byte[] bytes = request.getInputStream().readNBytes(limit + 1);
        if (bytes.length > limit) {
            throw tooLarge(limit);
        }
        try {
            JsonNode node = JSON.readTree(bytes);
            if (node == null || node.isMissingNode()) {
                throw malformed();
            }
            return node;
        } catch (JacksonException error) {
            throw malformed();
        }
    }

    private static ApiError tooLarge(int limit) {
        String message = limit == MAX_BODY_BYTES ? "Configuration requests are limited to 64 KiB."
                : "Execution evidence exceeds the request size limit.";
        return new ApiError(413, "PAYLOAD_TOO_LARGE", message);
    }

    private static ApiError malformed() {
        return new ApiError(400, "MALFORMED_REQUEST", "Send a single valid JSON value with unique keys.");
    }

    public static JsonNode object(JsonNode node, String path, String... knownFields) {
        if (!node.isObject()) {
            throw ApiError.invalid(path, "OBJECT_REQUIRED");
        }
        Set<String> permitted = Set.of(knownFields);
        for (String field : node.propertyNames()) {
            if (!permitted.contains(field)) {
                throw ApiError.invalid(path, "UNKNOWN_FIELD");
            }
        }
        return node;
    }

    public static String text(JsonNode node, String path, boolean nonBlank) {
        if (!node.isTextual() || node.asString().indexOf(0) >= 0
                || (nonBlank && node.asString().isBlank())) {
            throw ApiError.invalid(path, nonBlank ? "NONBLANK_STRING_REQUIRED" : "STRING_REQUIRED");
        }
        return node.asString();
    }

    public static int number(JsonNode node, String path, int max) {
        if (!node.isNumber() || !node.canConvertToExactIntegral() || !node.canConvertToInt()
                || node.asInt() < 1 || node.asInt() > max) {
            throw ApiError.invalid(path, "INTEGER_OUT_OF_RANGE");
        }
        return node.asInt();
    }

    public static boolean flag(JsonNode node, String path) {
        if (!node.isBoolean()) {
            throw ApiError.invalid(path, "BOOLEAN_REQUIRED");
        }
        return node.asBoolean();
    }

    public static List<String> strings(JsonNode node, String path) {
        if (!node.isArray()) {
            throw ApiError.invalid(path, "ARRAY_REQUIRED");
        }
        List<String> values = new ArrayList<>();
        for (JsonNode value : node) {
            values.add(text(value, path + "/" + values.size(), true));
        }
        return List.copyOf(values);
    }

    public static UUID id(String value) {
        try {
            UUID id = UUID.fromString(value);
            if (id.toString().equalsIgnoreCase(value)) {
                return id;
            }
        } catch (IllegalArgumentException ignored) {
            // Opaque IDs use the same error for unrecognized and nonexistent values.
        }
        throw ApiError.notFound();
    }
}
