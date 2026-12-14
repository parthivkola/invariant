package com.invariant.fixture;

import com.invariant.api.ApiError;
import com.invariant.comparison.ResponseSchema;
import tools.jackson.databind.JsonNode;

final class FixtureSchema {
    private FixtureSchema() {}

    static void validate(JsonNode node) {
        try {
            ResponseSchema.compile(node);
        } catch (ResponseSchema.Invalid error) {
            throw ApiError.invalid(error.path(), error.getMessage());
        }
    }
}
