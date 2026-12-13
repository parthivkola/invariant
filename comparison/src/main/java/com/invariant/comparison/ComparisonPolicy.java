package com.invariant.comparison;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;

public record ComparisonPolicy(
        List<String> comparedHeaders,
        List<String> ignoredPaths,
        BigDecimal numericTolerance,
        List<ArrayPolicy> arrayPolicies,
        ValueSeverity valueSeverity
) {
    // Empty overrides keep strict array order. Ordinary value drift is advisory by default.
    public static final ComparisonPolicy DEFAULT =
            new ComparisonPolicy(List.of(), List.of(), BigDecimal.ZERO, List.of(), ValueSeverity.WARNING);

    public ComparisonPolicy {
        comparedHeaders = List.copyOf(comparedHeaders);
        ignoredPaths = List.copyOf(ignoredPaths);
        Objects.requireNonNull(numericTolerance, "numericTolerance");
        arrayPolicies = List.copyOf(arrayPolicies);
        Objects.requireNonNull(valueSeverity, "valueSeverity");
    }

    public enum ValueSeverity {
        WARNING, BREAKING
    }

    /** The array pointer is relative to the response root. A keyed rule's key pointer is relative to each item. */
    public record ArrayPolicy(String pointer, ArrayOrder order, String keyPointer) {
    }

    public enum ArrayOrder {
        STRICT, UNORDERED, KEYED
    }
}
