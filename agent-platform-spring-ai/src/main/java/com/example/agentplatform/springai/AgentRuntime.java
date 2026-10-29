package com.example.agentplatform.springai;

import com.example.agentplatform.core.ExecutionMetadata;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.function.Function;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClientResponse;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * Agent 运行时路由器。
 *
 * <p>
 * Runtime 只负责 definition lookup、服务创建和统一调用入口；认证、会话记忆、 持久化、续传和业务协议由应用入口负责。
 * </p>
 */
public final class AgentRuntime {

    private final AgentRegistry registry;

    private final AgentChatServiceFactory factory;

    public AgentRuntime(AgentRegistry registry, AgentChatServiceFactory factory) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.factory = Objects.requireNonNull(factory, "factory");
    }

    public AgentChatService.Answer answer(String agentId, String message, Map<String, Object> context) {
        return answer(ExecutionMetadata.forAgent(agentId), message, context);
    }

    public Flux<AgentStreamEvent> answerStream(String agentId, String message, Map<String, Object> context) {
        return answerStream(ExecutionMetadata.forAgent(agentId), message, context);
    }

    public AgentChatService.Answer answer(ExecutionMetadata metadata, String message, Map<String, Object> context) {
        return answer(metadata, message, context, prompt -> {
        }, null);
    }

    public AgentChatService.Answer answer(ExecutionMetadata metadata, String message, Map<String, Object> context,
            Consumer<ChatClient.ChatClientRequestSpec> configure,
            Supplier<? extends AgentExecutionLifecycle<AgentChatService.Answer>> lifecycle) {
        Objects.requireNonNull(metadata, "metadata");
        Objects.requireNonNull(configure, "configure");
        AgentChatService.validateMessage(message, factory.properties().maxMessageLength());
        return service(metadata.agentId()).answer(metadata, message, context, configure, lifecycle);
    }

    public Flux<AgentStreamEvent> answerStream(ExecutionMetadata metadata, String message,
            Map<String, Object> context) {
        return answerStream(metadata, message, context, prompt -> {
        }, null);
    }

    /** 按 Agent 路由原生流，响应格式和工具编排由业务入口决定。 */
    public <T> Flux<T> executeStream(String agentId, ExecutionMetadata metadata,
            Function<AgentRequestContext, Flux<T>> operation,
            Supplier<? extends AgentExecutionLifecycle<T>> lifecycle) {
        Objects.requireNonNull(metadata, "metadata");
        if (metadata.agentId() == null) {
            metadata = new ExecutionMetadata(agentId, metadata.conversationId(), metadata.subjectId(),
                    metadata.tenantId(), metadata.workDir());
        }
        var executionMetadata = metadata;
        return Mono.fromCallable(() -> service(agentId))
            .subscribeOn(Schedulers.boundedElastic())
            .timeout(factory.properties().streamIdleTimeout())
            .flatMapMany(service -> service.executeStream(executionMetadata, operation, lifecycle));
    }

    /** 按 Agent 路由原生同步调用，返回值由业务定义。 */
    public <T> T execute(String agentId, ExecutionMetadata metadata, Function<AgentRequestContext, T> operation,
            Supplier<? extends AgentExecutionLifecycle<T>> lifecycle) {
        Objects.requireNonNull(metadata, "metadata");
        if (metadata.agentId() == null) {
            metadata = new ExecutionMetadata(agentId, metadata.conversationId(), metadata.subjectId(),
                    metadata.tenantId(), metadata.workDir());
        }
        return service(agentId).execute(metadata, operation, lifecycle);
    }

    /** 在订阅时查找定义，复用 Flux 时可看到业务已发布的配置更新。 */
    public Flux<AgentStreamEvent> answerStream(ExecutionMetadata metadata, String message, Map<String, Object> context,
            Consumer<ChatClient.ChatClientRequestSpec> configure,
            Supplier<? extends AgentExecutionLifecycle<AgentChatService.Answer>> lifecycle) {
        Objects.requireNonNull(metadata, "metadata");
        Objects.requireNonNull(configure, "configure");
        AgentChatService.validateMessage(message, factory.properties().maxMessageLength());
        var request = new AgentToolRequest(message, context);
        // 注册表允许阻塞式数据库实现；查询独立限时，不占用订阅方的事件线程。
        return Mono.fromCallable(() -> service(metadata.agentId()))
            .subscribeOn(Schedulers.boundedElastic())
            .timeout(factory.properties().streamIdleTimeout())
            .flatMapMany(service -> service.answerStream(metadata, request.message(), request.context(), configure,
                    lifecycle));
    }

    private AgentChatService service(String agentId) {
        AgentDefinition definition = registry.find(agentId).orElseThrow(() -> new AgentNotFoundException(agentId));
        return factory.create(definition.client(), definition.toolResolver(), definition.evidencePolicy());
    }

    /** 托管原生聊天：定义提供 Client，平台创建请求、选择工具并传播上下文。 */
    public Flux<ChatClientResponse> chatStream(ExecutionMetadata metadata, String message, Map<String, Object> context,
            Consumer<ChatClient.ChatClientRequestSpec> configure) {
        return chatStream(metadata, message, context, configure, null);
    }

    public Flux<ChatClientResponse> chatStream(ExecutionMetadata metadata, String message, Map<String, Object> context,
            Consumer<ChatClient.ChatClientRequestSpec> configure,
            Supplier<? extends AgentExecutionLifecycle<ChatClientResponse>> lifecycle) {
        Objects.requireNonNull(metadata, "metadata");
        Objects.requireNonNull(configure, "configure");
        AgentChatService.validateMessage(message, factory.properties().maxMessageLength());
        var request = new AgentToolRequest(message, context);
        return Mono.fromCallable(() -> service(metadata.agentId(), request))
            .subscribeOn(Schedulers.boundedElastic())
            .timeout(factory.properties().streamIdleTimeout())
            .flatMapMany(service -> service.chatStream(metadata, request, configure, lifecycle, this::callChild));
    }

    public ChatClientResponse chat(ExecutionMetadata metadata, String message, Map<String, Object> context,
            Consumer<ChatClient.ChatClientRequestSpec> configure) {
        return chat(metadata, message, context, configure, null);
    }

    public ChatClientResponse chat(ExecutionMetadata metadata, String message, Map<String, Object> context,
            Consumer<ChatClient.ChatClientRequestSpec> configure,
            Supplier<? extends AgentExecutionLifecycle<ChatClientResponse>> lifecycle) {
        Objects.requireNonNull(metadata, "metadata");
        Objects.requireNonNull(configure, "configure");
        AgentChatService.validateMessage(message, factory.properties().maxMessageLength());
        var request = new AgentToolRequest(message, context);
        var service = Mono.fromCallable(() -> service(metadata.agentId(), request))
            .subscribeOn(Schedulers.boundedElastic())
            .timeout(factory.properties().streamIdleTimeout())
            .block();
        return Objects.requireNonNull(service).chat(metadata, request, configure, null, lifecycle, this::callChild);
    }

    private ChatClientResponse callChild(AgentRequestContext parent, String agentId, AgentToolRequest request,
            Consumer<ChatClient.ChatClientRequestSpec> configure,
            Supplier<? extends AgentExecutionLifecycle<ChatClientResponse>> lifecycle) {
        AgentChatService.validateMessage(request.message(), factory.properties().maxMessageLength());
        Objects.requireNonNull(configure, "configure");
        var owner = parent.executionContext().metadata();
        var metadata = new ExecutionMetadata(agentId, owner.conversationId(), owner.subjectId(), owner.tenantId(),
                owner.workDir());
        var service = Mono
            .firstWithSignal(
                    Mono.fromCallable(() -> service(agentId, request)).subscribeOn(Schedulers.boundedElastic()),
                    parent.termination()
                        .then(Mono.<AgentChatService>error(
                                new java.util.concurrent.CancellationException("parent execution ended"))))
            .timeout(parent.remaining())
            .block();
        return Objects.requireNonNull(service).chat(metadata, request, configure, parent, lifecycle, this::callChild);
    }

    private AgentChatService service(String agentId, AgentToolRequest request) {
        AgentDefinition definition = registry.find(agentId, request)
            .orElseThrow(() -> new AgentNotFoundException(agentId));
        return factory.create(definition.client(), definition.toolResolver(), definition.evidencePolicy());
    }

}
