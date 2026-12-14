package com.invariant.agent;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

final class AgentJson {
    static final int MAX_BODY = 1024 * 1024;
    static final JsonMapper MAPPER = JsonMapper.builder(JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(64)
                    .maxNumberLength(128).maxStringLength(MAX_BODY).maxNameLength(2048).build()).build())
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .build();

    private AgentJson() {}

    static JsonNode readFile(Path path) throws IOException {
        try (var input = Files.newInputStream(path)) {
            byte[] bytes = input.readNBytes(2 * MAX_BODY + 1);
            if (bytes.length > 2 * MAX_BODY) {
                throw new IllegalArgumentException();
            }
            return read(bytes);
        }
    }

    static JsonNode read(byte[] bytes) {
        JsonNode value = MAPPER.readTree(bytes);
        if (value == null || value.isMissingNode()) {
            throw new IllegalArgumentException();
        }
        check(value, 16384);
        return value;
    }

    private static int check(JsonNode node, int remaining) {
        // Limit the cost of tree walks and decimal arithmetic, including inputs with short exponent notation.
        if (--remaining < 0 || (node.isNumber() && Math.abs((long) node.decimalValue().scale()) > 1024)) {
            throw new IllegalArgumentException();
        }
        for (JsonNode child : node) {
            remaining = check(child, remaining);
        }
        return remaining;
    }
}
