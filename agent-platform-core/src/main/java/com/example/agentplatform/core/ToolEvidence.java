package com.example.agentplatform.core;

import java.time.Instant;
import java.util.Map;

public record ToolEvidence(String tool, String source, Map<String, Object> arguments, Object result, Status status,
        Instant retrievedAt, long durationMs) {

    public static final String ERROR_FIELD = "error";

    public static final String CALLBACK_SOURCE = "TOOL_CALLBACK";

    public enum Status {

        SUCCEEDED, FAILED

    }
}
