package com.example.agentplatform.springai;

import org.springframework.ai.chat.client.ChatClient;
import com.example.agentplatform.core.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;
import com.example.agentplatform.springai.config.AgentProperties;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.observation.contextpropagation.ObservationThreadLocalAccessor;

public final class AgentChatService {

    private final ChatClient client;

    private final AgentToolResolver toolResolver;

    private final ObjectMapper json;

    private final AgentProperties properties;

    private final EvidencePolicy evidencePolicy;

    private final ObservationRegistry observationRegistry;

    public AgentChatService(ChatClient client, List<ToolCallbackProvider> providers, ObjectMapper json,
            AgentProperties properties, EvidencePolicy evidencePolicy, ObservationRegistry observationRegistry) {
        this(client, new DefaultAgentToolResolver(providers), json, properties, evidencePolicy, observationRegistry);
    }

    public AgentChatService(ChatClient client, AgentToolResolver toolResolver, ObjectMapper json,
            AgentProperties properties, EvidencePolicy evidencePolicy, ObservationRegistry observationRegistry) {
        this.client = client;
        this.toolResolver = java.util.Objects.requireNonNull(toolResolver, "toolResolver");
        this.json = json;
        this.properties = properties;
        this.evidencePolicy = evidencePolicy;
        this.observationRegistry = observationRegistry;
    }

    public Answer answer(String message, Map<String, Object> context) {
        return answer(message, context, prompt -> {
        });
    }

    /** 单次配置不修改共享 Client；工具、证据和执行约束仍由框架处理。 */
    public Answer answer(String message, Map<String, Object> context, Consumer<AgentPromptSpec> configure) {
        validateMessage(message);
        java.util.Objects.requireNonNull(configure, "configure");
        var request = new AgentToolRequest(message, context);
        var trace = new EvidenceTrace();
        var execution = new AgentExecution("sync", observationRegistry, observationRegistry.getCurrentObservation());
        try (var scope = execution.observation().openScope()) {
            String answer = prompt(request, configure, trace, execution.id()).call().content();
            validateOutputLength(answer == null ? 0 : answer.length());
            Answer result = finish(answer, trace, execution.id());
            execution.completed(result, trace);
            return result;
        }
        catch (RuntimeException error) {
            execution.failed(error, trace);
            if (trace.snapshot().isEmpty()) {
                throw new AgentExecutionException(execution.id(), error);
            }
            return failed(trace, execution.id());
        }
    }

    public Flux<StreamChunk> answerStream(String message, Map<String, Object> context) {
        return answerStream(message, context, prompt -> {
        });
    }

    /** 每次订阅都会重新执行 configure，配置函数应避免依赖可变共享状态。 */
    public Flux<StreamChunk> answerStream(String message, Map<String, Object> context,
            Consumer<AgentPromptSpec> configure) {
        validateMessage(message);
        java.util.Objects.requireNonNull(configure, "configure");
        var request = new AgentToolRequest(message, context);
        // defer 确保每次订阅都有独立的轨迹与正文，取消直接向上游传播。
        return Flux.deferContextual(contextView -> {
            var trace = new EvidenceTrace();
            var answer = new StringBuilder();
            var outputLength = new java.util.concurrent.atomic.AtomicLong();
            long generationStarted = System.nanoTime();
            var execution = new AgentExecution("stream", observationRegistry, contextView
                .getOrDefault(ObservationThreadLocalAccessor.KEY, observationRegistry.getCurrentObservation()));
            var content = Flux.defer(() -> {
                try (var scope = execution.observation().openScope()) {
                    return prompt(request, configure, trace, execution.id()).stream().content();
                }
            })
                .timeout(properties.streamIdleTimeout())
                // 总时长不被 token 或心跳刷新；超限以失败结束并取消上游，不能截断后标记成功。
                .timeout(Mono.delay(properties.streamMaxDuration()),
                        text -> Mono.delay(java.time.Duration.ofNanos(Math.max(0,
                                properties.streamMaxDuration().toNanos() - (System.nanoTime() - generationStarted)))))
                .doOnNext(text -> validateOutputLength(outputLength.addAndGet(text.length())))
                // 未取得证据的前置正文直接丢弃，不能在最终 complete 时才补做拦截。
                .filter(text -> trace.hasSuccessfulEvidence())
                .map(text -> {
                    answer.append(text);
                    return new StreamChunk(execution.id(), text, null);
                })
                .concatWith(Flux.defer(() -> {
                    Answer result = finish(answer.toString(), trace, execution.id());
                    execution.completed(result, trace);
                    return Flux.just(new StreamChunk(execution.id(), null, result));
                }))
                .onErrorResume(error -> {
                    execution.failed(error, trace);
                    return trace.snapshot().isEmpty() ? Flux.error(new AgentExecutionException(execution.id(), error))
                            : Flux.just(new StreamChunk(execution.id(), null, failed(trace, execution.id())));
                });
            // 首条只携带执行 ID，供应用发送 start；取消不会伪造 complete。
            return Flux.just(new StreamChunk(execution.id(), null, null)).concatWith(content).doFinally(signal -> {
                if (signal == reactor.core.publisher.SignalType.CANCEL) {
                    execution.cancelled(trace);
                }
            }).contextWrite(ctx -> ctx.put(ObservationThreadLocalAccessor.KEY, execution.observation()));
            // 工具含阻塞 HTTP 调用；Flux 本身不代表阻塞操作已被隔离。
        }).subscribeOn(Schedulers.boundedElastic());
    }

    private ChatClient.ChatClientRequestSpec prompt(AgentToolRequest request, Consumer<AgentPromptSpec> configure,
            EvidenceTrace trace, String executionId) {
        List<ToolCallback> selectedTools = validateTools(toolResolver.resolve(request), "toolResolver");
        ToolCallback[] callbacks = selectedTools.stream()
            .map(tool -> new EvidenceToolCallback(tool, trace, json, executionId))
            .toArray(ToolCallback[]::new);
        var prompt = client.prompt();
        configure.accept(new AgentPromptSpec(prompt));
        return prompt.user(request.message()).toolCallbacks(callbacks).toolContext(request.context());
    }

    private List<ToolCallback> validateTools(List<ToolCallback> tools, String source) {
        var unique = new LinkedHashMap<String, ToolCallback>();
        if (tools == null) {
            throw new IllegalArgumentException(source + " 返回了 null");
        }
        for (ToolCallback tool : tools) {
            if (tool == null || tool.getToolDefinition() == null) {
                throw new IllegalArgumentException(source + " 返回了无效工具");
            }
            String name = tool.getToolDefinition().name();
            if (name == null || name.isBlank()) {
                throw new IllegalArgumentException(source + " 返回了无名称工具");
            }
            if (unique.putIfAbsent(name, tool) != null) {
                throw new IllegalArgumentException(source + " 返回了重复工具: " + name);
            }
        }
        return List.copyOf(unique.values());
    }

    private Answer finish(String answer, EvidenceTrace trace, String executionId) {
        return evidencePolicy.evaluate(answer, trace, executionId);
    }

    private Answer failed(EvidenceTrace trace, String executionId) {
        return new Answer("执行未完成，无法确认业务结论。", AnswerEvidenceStatus.BLOCKED, "请核对工具执行状态；已完成的操作不会因后续失败而撤销。",
                trace.snapshot(), executionId);
    }

    private void validateMessage(String message) {
        if (message == null || message.isBlank() || message.length() > properties.maxMessageLength()) {
            throw new AgentRequestValidationException("问题长度必须为 1–" + properties.maxMessageLength() + " 字符");
        }
    }

    private void validateOutputLength(long length) {
        if (length > properties.maxOutputLength()) {
            throw new IllegalStateException("模型输出超过长度限制");
        }
    }

    public record StreamChunk(String executionId, String text, Answer result) {
    }

    public record Answer(String answer, AnswerEvidenceStatus evidenceStatus, String notice, List<ToolEvidence> tools,
            String executionId) {
    }

}
