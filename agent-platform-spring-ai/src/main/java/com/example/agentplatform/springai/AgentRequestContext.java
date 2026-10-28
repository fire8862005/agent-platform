package com.example.agentplatform.springai;

import com.example.agentplatform.core.EvidenceTrace;
import com.example.agentplatform.core.ToolEvidence;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;

/** 一次执行的增强能力；不创建或改写原生请求，也不解释业务上下文。 */
public final class AgentRequestContext {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(AgentRequestContext.class);

    private final String executionId;

    private final EvidenceTrace trace = new EvidenceTrace();

    private final AgentToolResolver resolver;

    private final ObjectMapper json;

    private volatile boolean blocked;

    AgentRequestContext(String executionId, AgentToolResolver resolver, ObjectMapper json) {
        this.executionId = executionId;
        this.resolver = resolver;
        this.json = json;
    }

    public String executionId() {
        return executionId;
    }

    public List<ToolEvidence> evidence() {
        return trace.snapshot();
    }

    /** 选择工具是可选增强；业务使用原生工具时可直接调用 wrap。 */
    public ToolCallback[] selectTools(AgentToolRequest request) {
        long started = System.nanoTime();
        log.info("agent.tools.select.start executionId={}", executionId);
        try {
            List<ToolCallback> tools = resolver.resolve(Objects.requireNonNull(request, "request"));
            if (tools == null) {
                throw new IllegalArgumentException("toolResolver 返回了 null");
            }
            var unique = new LinkedHashMap<String, ToolCallback>();
            for (ToolCallback tool : tools) {
                if (tool == null || tool.getToolDefinition() == null) {
                    throw new IllegalArgumentException("toolResolver 返回了无效工具");
                }
                String name = tool.getToolDefinition().name();
                if (name == null || name.isBlank()) {
                    throw new IllegalArgumentException("toolResolver 返回了无名称工具");
                }
                if (unique.putIfAbsent(name, tool) != null) {
                    throw new IllegalArgumentException("toolResolver 返回了重复工具: " + name);
                }
            }
            var callbacks = unique.values().stream().map(this::wrap).toArray(ToolCallback[]::new);
            log.info("agent.tools.select.end executionId={} status=SUCCEEDED durationMs={} toolCount={} tools={}",
                    executionId, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started), callbacks.length,
                    unique.keySet());
            return callbacks;
        }
        catch (RuntimeException | Error error) {
            log.warn("agent.tools.select.end executionId={} status=FAILED durationMs={} errorType={}", executionId,
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started), error.getClass().getName());
            throw error;
        }
    }

    /** 装饰业务原生回调，不经过工具选择器。包装结果仅供本次执行使用。 */
    public ToolCallback wrap(ToolCallback tool) {
        return new EvidenceToolCallback(Objects.requireNonNull(tool, "tool"), trace, json, executionId);
    }

    public ToolCallbackProvider wrap(ToolCallbackProvider provider) {
        Objects.requireNonNull(provider, "provider");
        return () -> java.util.Arrays.stream(provider.getToolCallbacks()).map(this::wrap).toArray(ToolCallback[]::new);
    }

    public void markBlocked() {
        blocked = true;
    }

    boolean isBlocked() {
        return blocked;
    }

    EvidenceTrace trace() {
        return trace;
    }

}
