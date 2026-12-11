package quick.start.boot.agentplatform.springai;

import java.util.Objects;
import java.util.function.Supplier;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.core.ParameterizedTypeReference;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/** 按 Agent ID 路由；直接复用已构建的完整 AgentClient（含上下文、工具、证据与可选自动历史）及受限子调用。 */
public final class AgentRuntime {

    private final AgentRegistry registry;

    private final AgentProperties properties;

    private final AgentRoutePolicy routePolicy;

    public AgentRuntime(AgentRegistry registry, AgentProperties properties) {
        this(registry, properties, AgentRoutePolicy.identity());
    }

    public AgentRuntime(AgentRegistry registry, AgentProperties properties, AgentRoutePolicy routePolicy) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.properties = Objects.requireNonNull(properties, "properties");
        this.routePolicy = Objects.requireNonNull(routePolicy, "routePolicy");
    }

    public AgentClient.Answer answer(AgentRequest request) {
        return answer(request, null);
    }

    public AgentClient.Answer answer(AgentRequest request,
            Supplier<? extends AgentExecutionLifecycle<AgentClient.Answer>> lifecycle) {
        validate(request);
        var resolved = Objects.requireNonNull(resolveTopLevel(request).block());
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
     * 按 Agent 注册路由，创建延迟启动的文本流及独立的受管工具退出信号。
     */
    public AgentStreamExecution streamExecution(AgentRequest request) {
        validate(request);
        return new AgentStreamExecution(tools -> answerStream(request, null, tools));
    }

    private Flux<AgentStreamEvent> answerStream(AgentRequest request,
            Supplier<? extends AgentExecutionLifecycle<AgentClient.Answer>> lifecycle, ManagedToolCalls tools) {
        validate(request);
        return resolveTopLevel(request).flatMapMany(
                resolved -> resolved.client().answerStream(resolved.request(), lifecycle, this::callChild, tools));
    }

    public ChatClientResponse chatResponse(AgentRequest request) {
        return chatResponse(request, null);
    }

    public ChatClientResponse chatResponse(AgentRequest request,
            Supplier<? extends AgentExecutionLifecycle<ChatClientResponse>> lifecycle) {
        validate(request);
        var resolved = Objects.requireNonNull(resolveTopLevel(request).block());
        return resolved.client().chatResponse(resolved.request(), null, lifecycle, this::callChild);
    }

    public Flux<ChatClientResponse> chatResponseStream(AgentRequest request) {
        return chatResponseStream(request, null);
    }

    public Flux<ChatClientResponse> chatResponseStream(AgentRequest request,
            Supplier<? extends AgentExecutionLifecycle<ChatClientResponse>> lifecycle) {
        validate(request);
        return resolveTopLevel(request).flatMapMany(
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
        var resolved = Objects.requireNonNull(resolveTopLevel(request).block());
        return resolved.client().entity(resolved.request(), type, lifecycle, this::callChild);
    }

    private void validate(AgentRequest request) {
        Objects.requireNonNull(request, "request");
        if (request.executionScope() != null) {
            request.executionScope().ensureActive();
        }
        AgentClient.validateMessage(request.message(), properties.maxMessageLength());
        String id = request.metadata().agentId();
        if (id == null || id.isBlank()) {
            throw new AgentRequestValidationException("Runtime 请求必须指定 agentId");
        }
    }

    private Mono<Resolved> resolve(AgentRequest request) {
        var source = Mono.fromCallable(() -> {
            var prepared = request.materializeContext();
            var id = prepared.metadata().agentId();
            var client = registry.find(id, prepared.toolRequest()).orElseThrow(() -> new AgentNotFoundException(id));
            if (!id.equals(client.id())) {
                throw new IllegalStateException(
                        "resolved agent id mismatch: expected=" + id + ", actual=" + client.id());
            }
            prepared = prepared.bind(client.id());
            return new Resolved(client, prepared);
        }).subscribeOn(Schedulers.boundedElastic()).timeout(properties.registryLookupTimeout());
        return request.executionScope() == null ? source : request.executionScope().guard(source.flux()).single();
    }

    private Mono<Resolved> resolveTopLevel(AgentRequest request) {
        var source = Mono.fromCallable(() -> route(request.materializeContext()))
            .subscribeOn(Schedulers.boundedElastic())
            .timeout(properties.registryLookupTimeout());
        var routed = request.executionScope() == null ? source : request.executionScope().guard(source.flux()).single();
        return routed.flatMap(this::resolve);
    }

    private AgentRequest route(AgentRequest request) {
        String agentId = routePolicy.route(request);
        if (agentId == null || agentId.isBlank()) {
            throw new AgentRequestValidationException("Agent 路由必须返回非空 Agent ID");
        }
        return request.routeTo(agentId);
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
