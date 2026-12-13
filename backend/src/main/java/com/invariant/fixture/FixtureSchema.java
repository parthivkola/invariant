package com.invariant.fixture;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.invariant.api.ApiError;
import com.networknt.schema.OutputFormat;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;

import tools.jackson.databind.JsonNode;

final class FixtureSchema {
    private static final String DIALECT = "https://json-schema.org/draft/2020-12/schema";
    private static final Set<String> MAPS = Set.of("$defs", "definitions", "properties", "patternProperties",
            "dependentSchemas");
    private static final Set<String> ARRAYS = Set.of("allOf", "anyOf", "oneOf", "prefixItems");
    private static final Set<String> CHILDREN = Set.of("additionalProperties", "unevaluatedProperties",
            "propertyNames", "items", "unevaluatedItems", "contains", "if", "then", "else", "not", "contentSchema");
    private static final Set<String> FORBIDDEN = Set.of("$id", "$anchor", "$dynamicAnchor", "$dynamicRef",
            "$recursiveAnchor", "$recursiveRef", "$vocabulary");

    private static final SchemaRegistry REGISTRY = SchemaRegistry.withDefaultDialect(
            SpecificationVersion.DRAFT_2020_12, builder -> builder.resourceLoaders(loaders ->
                    loaders.add(iri -> {
                        // The bundled dialect uses classpath resources. Authored schemas get no URL or file loader.
                        if ("classpath".equals(iri.getScheme())) {
                            return null;
                        }
                        throw new IllegalArgumentException("External schema resources are disabled.");
                    })));
    private static final Schema META = REGISTRY.getSchema(SchemaLocation.of(DIALECT));

    private FixtureSchema() {}

    static void validate(JsonNode node) {
        if (node.isBoolean()) {
            return;
        }
        Map<String, List<String>> edges = new HashMap<>();
        inspect(node, "", edges, 0);
        budget("", edges, new HashMap<>(), new HashSet<>(), 0);
        try {
            if (!META.validate(node, OutputFormat.BOOLEAN)) {
                throw ApiError.invalid("/schema", "INVALID_JSON_SCHEMA");
            }
            REGISTRY.getSchema(node).initializeValidators();
        } catch (ApiError error) {
            throw error;
        } catch (RuntimeException error) {
            throw ApiError.invalid("/schema", "INVALID_JSON_SCHEMA");
        }
    }

    private static void inspect(JsonNode node, String pointer, Map<String, List<String>> edges, int depth) {
        if (depth > 24 || edges.size() >= 128) {
            throw ApiError.invalid("/schema" + pointer, "SCHEMA_TOO_COMPLEX");
        }
        if (!node.isObject() && !node.isBoolean()) {
            throw ApiError.invalid("/schema" + pointer, "INVALID_JSON_SCHEMA");
        }
        List<String> children = new ArrayList<>();
        edges.put(pointer, children);
        if (node.has("$schema") && (!pointer.isEmpty() || !DIALECT.equals(node.path("$schema").asString()))) {
            throw ApiError.invalid("/schema" + pointer + "/$schema", "UNSUPPORTED_SCHEMA_DIALECT");
        }
        for (var field : node.properties()) {
            String key = field.getKey();
            JsonNode child = field.getValue();
            String path = pointer + "/" + escape(key);
            if (FORBIDDEN.contains(key)) {
                throw ApiError.invalid("/schema" + path, "UNSUPPORTED_SCHEMA_KEYWORD");
            }
            if (key.equals("$ref")) {
                children.add(reference(child, path));
            } else if (MAPS.contains(key)) {
                for (var entry : child.properties()) {
                    add(entry.getValue(), path + "/" + escape(entry.getKey()), children, edges, depth);
                }
            } else if (ARRAYS.contains(key)) {
                for (int index = 0; index < child.size() && child.isArray(); index++) {
                    add(child.get(index), path + "/" + index, children, edges, depth);
                }
            } else if (CHILDREN.contains(key)) {
                add(child, path, children, edges, depth);
            }
        }
    }

    private static String reference(JsonNode child, String path) {
        String value = child.asString("");
        try {
            if (child.isTextual() && (value.equals("#") || value.startsWith("#/"))) {
                String fragment = URI.create(value).getFragment();
                if (FixtureValidator.isPointer(fragment)) {
                    return fragment;
                }
            }
        } catch (IllegalArgumentException ignored) {
            // Return a field-specific issue for malformed fragments too.
        }
        throw ApiError.invalid("/schema" + path, "LOCAL_SCHEMA_REFERENCE_REQUIRED");
    }

    private static void add(JsonNode child, String path, List<String> children, Map<String, List<String>> edges, int depth) {
        children.add(path);
        inspect(child, path, edges, depth + 1);
    }

    private static int budget(String pointer, Map<String, List<String>> edges, Map<String, Integer> costs,
                              Set<String> visiting, int depth) {
        if (depth > 32) {
            throw ApiError.invalid("/schema", "SCHEMA_TOO_COMPLEX");
        }
        if (costs.containsKey(pointer)) {
            return costs.get(pointer);
        }
        if (!edges.containsKey(pointer) || !visiting.add(pointer)) {
            throw ApiError.invalid("/schema", "UNRESOLVED_OR_CYCLIC_SCHEMA_REFERENCE");
        }
        int total = 1;
        for (String child : edges.get(pointer)) {
            total += budget(child, edges, costs, visiting, depth + 1);
            if (total > 512) {
                throw ApiError.invalid("/schema", "SCHEMA_TOO_COMPLEX");
            }
        }
        visiting.remove(pointer);
        costs.put(pointer, total);
        return total;
    }

    private static String escape(String token) {
        return token.replace("~", "~0").replace("/", "~1");
    }
}
