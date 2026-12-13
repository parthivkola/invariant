package com.invariant.fixture;

import java.util.List;
import java.util.Map;
import java.util.Objects;

import tools.jackson.databind.JsonNode;

public record FixtureRequest(
        Method method,
        String path,
        List<QueryParameter> query,
        Map<String, HeaderValue> headers,
        JsonNode body
) {
    // A list preserves repeated query keys. Java null means no body, while a JSON null node represents a body.
    public FixtureRequest {
        method = Objects.requireNonNullElse(method, Method.GET);
        Objects.requireNonNull(path, "path");
        query = query == null ? List.of() : List.copyOf(query);
        headers = headers == null ? Map.of() : Map.copyOf(headers);
    }

    public enum Method {
        GET, HEAD, OPTIONS, POST, PUT, PATCH, DELETE
    }

    public record QueryParameter(String name, String value) {
    }

    public sealed interface HeaderValue permits LiteralHeader, SecretReference {
    }

    public record LiteralHeader(String value) implements HeaderValue {
    }

    /** Carries the name the agent resolves in its local environment. */
    public record SecretReference(String secretRef) implements HeaderValue {
    }
}
