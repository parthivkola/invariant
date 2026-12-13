package com.invariant.api;

import java.util.Arrays;
import java.util.UUID;

public final class EntityTag {
    private EntityTag() {}

    public static String of(UUID id, long version) {
        return "\"" + id + ":" + version + "\"";
    }

    public static void require(String supplied, String current) {
        if (supplied == null || supplied.isBlank()) {
            throw new ApiError(428, "PRECONDITION_REQUIRED", "Supply the current ETag in If-Match.");
        }
        // Require a concrete strong tag so a wildcard cannot bypass the version check.
        if (Arrays.stream(supplied.split(",")).map(String::strip).noneMatch(current::equals)) {
            throw new ApiError(412, "STALE_RESOURCE", "Reload the resource and retry with its current ETag.");
        }
    }
}
