package com.example.agentplatform.core;

import java.time.Instant;
import java.util.Map;
import java.util.concurrent.TimeUnit;

public final class ToolExecutionGateway {

    private final ToolExecutionPolicy policy;

    public ToolExecutionGateway(ToolExecutionPolicy policy) {
        this.policy = policy;
    }

    public ToolEvidence execute(ToolDefinition definition, ToolHandler handler, Map<String, Object> arguments,
            ToolInvocationContext context, EvidenceTrace trace) {
        long started = System.nanoTime();
        try {
            policy.checkPermission(definition, context);
            policy.checkArguments(definition, arguments);
            policy.checkConfirmation(definition, context);
            Object result = policy.sanitizeResult(definition, handler.execute(arguments, context), context);
            ToolEvidence evidence = new ToolEvidence(definition.name(), definition.kind().name(), arguments, result,
                    ToolEvidence.Status.SUCCEEDED, Instant.now(), elapsed(started));
            trace.add(evidence);
            return evidence;
        }
        catch (ToolRejectedException | ConfirmationRequiredException error) {
            ToolEvidence evidence = new ToolEvidence(definition.name(), definition.kind().name(), arguments,
                    Map.of(ToolEvidence.ERROR_FIELD, error.getMessage()), ToolEvidence.Status.BLOCKED, Instant.now(),
                    elapsed(started));
            trace.add(evidence);
            throw error;
        }
        catch (RuntimeException error) {
            ToolEvidence evidence = new ToolEvidence(definition.name(), definition.kind().name(), arguments,
                    Map.of(ToolEvidence.ERROR_FIELD, "工具执行失败"), ToolEvidence.Status.FAILED, Instant.now(),
                    elapsed(started));
            trace.add(evidence);
            throw error;
        }
    }

    private long elapsed(long started) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
    }

}
