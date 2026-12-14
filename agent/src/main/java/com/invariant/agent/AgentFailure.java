package com.invariant.agent;

/** Only these codes may cross the execution boundary. */
final class AgentFailure extends RuntimeException {
    enum Code {
        TARGET_TIMEOUT, TARGET_UNREACHABLE, LOCAL_MAPPING_MISSING, SECRET_REFERENCE_MISSING,
        TARGET_POLICY_DENIED, MUTATION_ISOLATION_MISSING, PINNED_FORMAT_UNSUPPORTED,
        REDACTION_FAILED, RESULT_VALIDATION_FAILED, EXECUTOR_FAILURE
    }

    final Code code;

    AgentFailure(Code code) {
        this.code = code;
    }
}
