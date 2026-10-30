package com.example.agentplatform.springai;

import java.util.Objects;
import java.util.function.Supplier;
import org.springframework.ai.chat.client.ChatClientResponse;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/** 按 Agent ID 路由；所有聊天入口共用定义解析、托管工具及受限子调用。 */
public final class AgentRuntime {

    private final AgentRegistry registry;

    private final AgentChatServiceFactory factory;

    public AgentRuntime(AgentRegistry registry, AgentChatServiceFactory factory) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.factory = Objects.requireNonNull(factory, "factory");
    }

    public AgentChatService.Answer answer(AgentRequest request) {
        return answer(request, null);
    }

    public AgentChatService.Answer answer(AgentRequest request,
            Supplier<? extends AgentExecutionLifecycle<AgentChatService.Answer>> lifecycle) {
        validate(request);
        var resolved = Objects.requireNonNull(resolve(request).block());
        return resolved.service().answer(resolved.request(), lifecycle, this::callChild);
    }

    public Flux<AgentStreamEvent> answerStream(AgentRequest request) {
        return answerStream(request, null);
    }

    public Flux<AgentStreamEvent> answerStream(AgentRequest request,
            Supplier<? extends AgentExecutionLifecycle<AgentChatService.Answer>> lifecycle) {
        validate(request);
        return resolve(request)
            .flatMapMany(resolved -> resolved.service().answerStream(resolved.request(), lifecycle, this::callChild));
    }

    public ChatClientResponse chatResponse(AgentRequest request) {
        return chatResponse(request, null);
    }

    public ChatClientResponse chatResponse(AgentRequest request,
            Supplier<? extends AgentExecutionLifecycle<ChatClientResponse>> lifecycle) {
        validate(request);
        var resolved = Objects.requireNonNull(resolve(request).block());
        return resolved.service().chatResponse(resolved.request(), null, lifecycle, this::callChild);
    }

    public Flux<ChatClientResponse> chatResponseStream(AgentRequest request) {
        return chatResponseStream(request, null);
    }

    public Flux<ChatClientResponse> chatResponseStream(AgentRequest request,
            Supplier<? extends AgentExecutionLifecycle<ChatClientResponse>> lifecycle) {
        validate(request);
        return resolve(request).flatMapMany(
                resolved -> resolved.service().chatResponseStream(resolved.request(), lifecycle, this::callChild));
    }

    private void validate(AgentRequest request) {
        Objects.requireNonNull(request, "request");
        AgentChatService.validateMessage(request.message(), factory.properties().maxMessageLength());
        String id = request.metadata().agentId();
        if (id == null || id.isBlank())
            throw new AgentRequestValidationException("Runtime 请求必须指定 agentId");
    }

    private Mono<Resolved> resolve(AgentRequest request) {
        return Mono.fromCallable(() -> {
            var prepared = request.prepare();
            var id = prepared.metadata().agentId();
            var definition = registry.find(id, prepared.toolRequest())
                .orElseThrow(() -> new AgentNotFoundException(id));
            prepared = prepared.bind(definition.id());
            return new Resolved(factory.create(definition), prepared);
        }).subscribeOn(Schedulers.boundedElastic()).timeout(factory.properties().registryLookupTimeout());
    }

    private ChatClientResponse callChild(AgentRequestContext parent, AgentRequest request,
            Supplier<? extends AgentExecutionLifecycle<ChatClientResponse>> lifecycle) {
        validate(request);
        var child = request.childMetadata(parent.executionContext().metadata());
        var resolved = Mono
            .firstWithSignal(resolve(child),
                    parent.termination()
                        .then(Mono
                            .<Resolved>error(new java.util.concurrent.CancellationException("parent execution ended"))))
            .timeout(parent.remaining())
            .block();
        var value = Objects.requireNonNull(resolved);
        return value.service().chatResponse(value.request(), parent, lifecycle, this::callChild);
    }

    private record Resolved(AgentChatService service, AgentRequest request) {
    }

}
