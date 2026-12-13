package com.invariant.fixture;

import java.util.Objects;

import com.invariant.comparison.ComparisonPolicy;
import tools.jackson.databind.JsonNode;

public record Fixture(
        String name,
        FixtureRequest request,
        JsonNode schema,
        ComparisonPolicy policy,
        boolean mandatory
) {
    // This identifies the fixture format shared with the agent independently of the application release.
    public static final int FORMAT_VERSION = 1;

    public Fixture {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(request, "request");
        policy = Objects.requireNonNullElse(policy, ComparisonPolicy.DEFAULT);
    }
}
