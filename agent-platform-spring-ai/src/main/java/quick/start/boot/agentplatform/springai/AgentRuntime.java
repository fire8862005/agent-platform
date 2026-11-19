package quick.start.boot.agentplatform.springai;

import java.util.Objects;
import java.util.function.Supplier;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.core.ParameterizedTypeReference;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/** 按 Agent ID 路由；所有聊天入口共用定义解析、托管工具及受限子调用。 */
public final class AgentRuntime {

    private final AgentRegistry registry;

    private final AgentClientFactory factory;

    public AgentRuntime(AgentRegistry registry, AgentClientFactory factory) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.factory = Objects.requireNonNull(factory, "factory");
    }

    public AgentClient.Answer answer(AgentRequest request) {
        return answer(request, null);
    }

    public AgentClient.Answer answer(AgentRequest request,
            Supplier<? extends AgentExecutionLifecycle<AgentClient.Answer>> lifecycle) {
        validate(request);
        var resolved = Objects.requireNonNull(resolve(request).block());
        return resolved.client().answer(resolved.request(), lifecycle, this::callChild);
    }

    public Flux<AgentStreamEvent> answerStream(AgentRequest request) {
        return answerStream(request, null);
    }

    public Flux<AgentStreamEvent> answerStream(AgentRequest request,
            Supplier<? extends AgentExecutionLifecycle<AgentClient.Answer>> lifecycle) {
        return answerStream(request, lifecycle, null);
    }

    /**
     * Creates one lazy routed text stream and a separate managed-tool completion signal.
     */
    public AgentStreamExecution streamExecution(AgentRequest request) {
        return new AgentStreamExecution(tools -> answerStream(request, null, tools));
    }

    private Flux<AgentStreamEvent> answerStream(AgentRequest request,
            Supplier<? extends AgentExecutionLifecycle<AgentClient.Answer>> lifecycle, ManagedToolCalls tools) {
        validate(request);
        return resolve(request).flatMapMany(
                resolved -> resolved.client().answerStream(resolved.request(), lifecycle, this::callChild, tools));
    }

    public ChatClientResponse chatResponse(AgentRequest request) {
        return chatResponse(request, null);
    }

    public ChatClientResponse chatResponse(AgentRequest request,
            Supplier<? extends AgentExecutionLifecycle<ChatClientResponse>> lifecycle) {
        validate(request);
        var resolved = Objects.requireNonNull(resolve(request).block());
        return resolved.client().chatResponse(resolved.request(), null, lifecycle, this::callChild);
    }

    public Flux<ChatClientResponse> chatResponseStream(AgentRequest request) {
        return chatResponseStream(request, null);
    }

    public Flux<ChatClientResponse> chatResponseStream(AgentRequest request,
            Supplier<? extends AgentExecutionLifecycle<ChatClientResponse>> lifecycle) {
        validate(request);
        return resolve(request).flatMapMany(
                resolved -> resolved.client().chatResponseStream(resolved.request(), lifecycle, this::callChild));
    }

    public <T> T entity(AgentRequest request, Class<T> type) {
        return entity(request, type, null);
    }

    public <T> T entity(AgentRequest request, Class<T> type, Supplier<? extends AgentExecutionLifecycle<T>> lifecycle) {
        Objects.requireNonNull(type, "type");
        return entity(request, ParameterizedTypeReference.forType(type), lifecycle);
    }

    public <T> T entity(AgentRequest request, ParameterizedTypeReference<T> type) {
        return entity(request, type, null);
    }

    public <T> T entity(AgentRequest request, ParameterizedTypeReference<T> type,
            Supplier<? extends AgentExecutionLifecycle<T>> lifecycle) {
        validate(request);
        Objects.requireNonNull(type, "type");
        var resolved = Objects.requireNonNull(resolve(request).block());
        return resolved.client().entity(resolved.request(), type, lifecycle, this::callChild);
    }

    private void validate(AgentRequest request) {
        Objects.requireNonNull(request, "request");
        AgentClient.validateMessage(request.message(), factory.properties().maxMessageLength());
        String id = request.metadata().agentId();
        if (id == null || id.isBlank())
            throw new AgentRequestValidationException("Runtime 请求必须指定 agentId");
    }

    private Mono<Resolved> resolve(AgentRequest request) {
        var source = Mono.fromCallable(() -> {
            var prepared = request.materializeContext();
            var id = prepared.metadata().agentId();
            var definition = registry.find(id, prepared.toolRequest())
                .orElseThrow(() -> new AgentNotFoundException(id));
            prepared = prepared.bind(definition.id());
            return new Resolved(factory.create(definition), prepared);
        }).subscribeOn(Schedulers.boundedElastic()).timeout(factory.properties().registryLookupTimeout());
        return request.executionScope() == null ? source : request.executionScope().guard(source.flux()).single();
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
        return value.client().chatResponse(value.request(), parent, lifecycle, this::callChild);
    }

    private record Resolved(AgentClient client, AgentRequest request) {
    }

}
