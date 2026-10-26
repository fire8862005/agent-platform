package com.example.agentplatform.springai;

import com.example.agentplatform.core.EvidenceTrace;
import com.example.agentplatform.core.ToolEvidence;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;

/** 只记录本次请求的回调执行，不定义业务授权或改变 Spring AI 的调用契约。 */
public final class EvidenceToolCallback implements ToolCallback {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(EvidenceToolCallback.class);

    private final String executionId;

    private final ToolCallback delegate;

    private final EvidenceTrace trace;

    private final ObjectMapper json;

    public EvidenceToolCallback(ToolCallback delegate, EvidenceTrace trace, ObjectMapper json) {
        this(delegate, trace, json, java.util.UUID.randomUUID().toString());
    }

    public EvidenceToolCallback(ToolCallback delegate, EvidenceTrace trace, ObjectMapper json, String executionId) {
        this.delegate = delegate;
        this.trace = trace;
        this.json = json;
        this.executionId = executionId;
    }

    @Override
    public ToolDefinition getToolDefinition() {
        return delegate.getToolDefinition();
    }

    @Override
    public ToolMetadata getToolMetadata() {
        return delegate.getToolMetadata();
    }

    @Override
    public String call(String input) {
        return record(input, () -> delegate.call(input));
    }

    @Override
    public String call(String input, ToolContext context) {
        return record(input, () -> delegate.call(input, context));
    }

    private String record(String input, java.util.function.Supplier<String> invocation) {
        var arguments = evidenceArguments(input);
        long started = System.nanoTime();
        try {
            String result = invocation.get();
            add(arguments, evidenceResult(result), ToolEvidence.Status.SUCCEEDED, started);
            return result;
        }
        catch (RuntimeException error) {
            // 业务异常原样传播给调用方，公开证据不暴露异常中的凭据或下游细节。
            add(arguments, Map.of(ToolEvidence.ERROR_FIELD, "工具执行失败"), ToolEvidence.Status.FAILED, started);
            throw error;
        }
    }

    private void add(Map<String, Object> arguments, Object result, ToolEvidence.Status status, long started) {
        log.info("agent.tool.end executionId={} tool={} status={} durationMs={}", executionId,
                getToolDefinition().name(), status, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
        trace.add(new ToolEvidence(getToolDefinition().name(), ToolEvidence.CALLBACK_SOURCE, arguments, result, status,
                Instant.now(), TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)));
    }

    private Map<String, Object> evidenceArguments(String input) {
        try {
            Map<String, Object> arguments = json.readValue(input, new TypeReference<Map<String, Object>>() {
            });
            return arguments == null ? Map.of() : arguments;
        }
        catch (Exception error) {
            // 解析仅用于记录；参数是否合法由原生回调和业务系统判断。
            return Map.of();
        }
    }

    private Object evidenceResult(String result) {
        if (result == null) {
            return null;
        }
        try {
            return json.readValue(result, Object.class);
        }
        catch (Exception error) {
            return result;
        }
    }

}
