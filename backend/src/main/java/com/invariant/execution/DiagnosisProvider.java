package com.invariant.execution;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;

/** Adapter boundary for providers that can analyze the bounded sanitized evidence format. */
interface DiagnosisProvider {
    record Answer(JsonNode output, JsonNode metadata) {}

    Answer analyze(DiagnosisProviderSettingsService.Credentials credentials, ArrayNode items) throws Exception;

    boolean testMode();
}
