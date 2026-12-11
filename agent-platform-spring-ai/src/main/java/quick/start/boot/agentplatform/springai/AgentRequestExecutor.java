package quick.start.boot.agentplatform.springai;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.observation.contextpropagation.ObservationThreadLocalAccessor;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Supplier;
import quick.start.boot.agentplatform.core.ExecutionEventSink;
import quick.start.boot.agentplatform.core.ExecutionMetadata;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import tools.jackson.databind.ObjectMapper;

/** 共享的执行治理组件；每次调用或订阅独立创建上下文和来源轨迹。 */
public final class AgentRequestExecutor {

    private final AgentToolResolver resolver;

    private final ObjectMapper json;

    private final AgentProperties properties;

    private final ObservationRegistry observations;

    private final ExecutionEventSink events;

    private final AgentExecutionLimits limits;

    private final ToolResultPolicy toolResultPolicy;

    private final AgentExecutionMetrics metrics;

    private final ManagedExecutionPipeline pipeline = new ManagedExecutionPipeline(this);

    private final AnswerExecutionPipeline answerPipeline = new AnswerExecutionPipeline(this, pipeline);

    public AgentRequestExecutor(AgentToolResolver resolver, ObjectMapper json, AgentProperties properties,
            ObservationRegistry observations) {
        this(resolver, json, properties, observations, ExecutionEventSink.NOOP);
    }

    public AgentRequestExecutor(AgentToolResolver resolver, ObjectMapper json, AgentProperties properties,
            ObservationRegistry observations, ExecutionEventSink events) {
        this(resolver, json, properties, observations, events, AgentExecutionLimits.DEFAULT);
    }

    public AgentRequestExecutor(AgentToolResolver resolver, ObjectMapper json, AgentProperties properties,
            ObservationRegistry observations, ExecutionEventSink events, AgentExecutionLimits limits) {
        this(resolver, json, properties, observations, events, limits, ToolResultPolicy.DEFAULT);
    }

    public AgentRequestExecutor(AgentToolResolver resolver, ObjectMapper json, AgentProperties properties,
            ObservationRegistry observations, ExecutionEventSink events, AgentExecutionLimits limits,
            ToolResultPolicy toolResultPolicy) {
        this(resolver, json, properties, observations, events, limits, toolResultPolicy, AgentExecutionMetrics.NOOP);
    }

    public AgentRequestExecutor(AgentToolResolver resolver, ObjectMapper json, AgentProperties properties,
            ObservationRegistry observations, ExecutionEventSink events, AgentExecutionLimits limits,
            ToolResultPolicy toolResultPolicy, AgentExecutionMetrics metrics) {
        this.resolver = Objects.requireNonNull(resolver, "resolver");
        this.json = Objects.requireNonNull(json, "json");
        this.properties = Objects.requireNonNull(properties, "properties");
        this.observations = Objects.requireNonNull(observations, "observations");
        this.events = Objects.requireNonNull(events, "events");
        this.limits = Objects.requireNonNull(limits, "limits");
        this.toolResultPolicy = Objects.requireNonNull(toolResultPolicy, "toolResultPolicy");
        this.metrics = Objects.requireNonNull(metrics, "metrics");
    }

    public <T> T call(Function<AgentRequestContext, T> operation) {
        return call(operation, null);
    }

    public <T> T call(Function<AgentRequestContext, T> operation,
            Supplier<? extends AgentExecutionLifecycle<T>> lifecycle) {
        return call(operation, lifecycle, resolver);
    }

    /** 本次工具选择器只绑定到本次上下文，不改变共享执行器的默认配置。 */
    public <T> T call(Function<AgentRequestContext, T> operation,
            Supplier<? extends AgentExecutionLifecycle<T>> lifecycle, AgentToolResolver toolResolver) {
        return call(ExecutionMetadata.empty(), operation, lifecycle, toolResolver);
    }

    public <T> T call(ExecutionMetadata metadata, Function<AgentRequestContext, T> operation,
            Supplier<? extends AgentExecutionLifecycle<T>> lifecycle, AgentToolResolver toolResolver) {
        return managedCall(metadata, operation, lifecycle, toolResolver, null);
    }

    public <T> Flux<T> stream(Function<AgentRequestContext, Flux<T>> operation) {
        return stream(operation, null);
    }

    public <T> Flux<T> stream(Function<AgentRequestContext, Flux<T>> operation,
            Supplier<? extends AgentExecutionLifecycle<T>> lifecycle) {
        return stream(operation, lifecycle, resolver);
    }

    /** 重复订阅保留所选 resolver，每次订阅仍创建独立上下文。 */
    public <T> Flux<T> stream(Function<AgentRequestContext, Flux<T>> operation,
            Supplier<? extends AgentExecutionLifecycle<T>> lifecycle, AgentToolResolver toolResolver) {
        return stream(ExecutionMetadata.empty(), operation, lifecycle, toolResolver);
    }

    public <T> Flux<T> stream(ExecutionMetadata metadata, Function<AgentRequestContext, Flux<T>> operation,
            Supplier<? extends AgentExecutionLifecycle<T>> lifecycle, AgentToolResolver toolResolver) {
        return stream(metadata, operation, lifecycle, toolResolver, null);
    }

    <T> Flux<T> stream(ExecutionMetadata metadata, Function<AgentRequestContext, Flux<T>> operation,
            Supplier<? extends AgentExecutionLifecycle<T>> lifecycle, AgentToolResolver toolResolver,
            AgentRequestContext parent) {
        return stream(metadata, operation, lifecycle, toolResolver, parent, AgentExecutionPolicy.INHERIT);
    }

    <T> Flux<T> stream(ExecutionMetadata metadata, Function<AgentRequestContext, Flux<T>> operation,
            Supplier<? extends AgentExecutionLifecycle<T>> lifecycle, AgentToolResolver toolResolver,
            AgentRequestContext parent, AgentExecutionPolicy policy) {
        return stream(metadata, operation, lifecycle, toolResolver, parent, policy, null);
    }

    <T> Flux<T> stream(ExecutionMetadata metadata, Function<AgentRequestContext, Flux<T>> operation,
            Supplier<? extends AgentExecutionLifecycle<T>> lifecycle, AgentToolResolver toolResolver,
            AgentRequestContext parent, AgentExecutionPolicy policy, AgentExecutionScope scope) {
        return stream(metadata, operation, lifecycle, toolResolver, parent, policy, scope, null);
    }

    <T> Flux<T> stream(ExecutionMetadata metadata, Function<AgentRequestContext, Flux<T>> operation,
            Supplier<? extends AgentExecutionLifecycle<T>> lifecycle, AgentToolResolver toolResolver,
            AgentRequestContext parent, AgentExecutionPolicy policy, AgentExecutionScope scope,
            ManagedToolCalls tools) {
        Objects.requireNonNull(metadata, "metadata");
        Objects.requireNonNull(operation, "operation");
        Objects.requireNonNull(toolResolver, "toolResolver");
        var effective = executionPolicy(policy);
        Duration idleTimeout = effective.streamIdleTimeout();
        return pipeline.execute("stream", metadata, toolResolver, parent, effective, scope, tools, lifecycle, run -> {
            var context = run.context();
            var startPhase = Mono.fromRunnable(run::startLifecycle).subscribeOn(Schedulers.boundedElastic());
            Flux<T> workPhase = Flux.defer(() -> invokeStream(operation, context, run.execution().observation()))
                .subscribeOn(Schedulers.boundedElastic())
                .timeout(idleTimeout)
                .publishOn(Schedulers.boundedElastic())
                .doOnNext(value -> {
                    context.ensureActive();
                    context.recordResult(value);
                    run.notifyResult(value);
                });
            Mono<T> finalizePhase = Mono.defer(() -> run.finishLifecycle(null).then(Mono.empty()));
            return startPhase.thenMany(workPhase).concatWith(finalizePhase);
        });
    }

    <T> T managedCall(ExecutionMetadata metadata, Function<AgentRequestContext, T> operation,
            Supplier<? extends AgentExecutionLifecycle<T>> lifecycle, AgentToolResolver toolResolver,
            AgentRequestContext parent) {
        return managedCall(metadata, operation, lifecycle, toolResolver, parent, AgentExecutionPolicy.INHERIT);
    }

    <T> T managedCall(ExecutionMetadata metadata, Function<AgentRequestContext, T> operation,
            Supplier<? extends AgentExecutionLifecycle<T>> lifecycle, AgentToolResolver toolResolver,
            AgentRequestContext parent, AgentExecutionPolicy policy) {
        return managedCall(metadata, operation, lifecycle, toolResolver, parent, policy, null);
    }

    <T> T managedCall(ExecutionMetadata metadata, Function<AgentRequestContext, T> operation,
            Supplier<? extends AgentExecutionLifecycle<T>> lifecycle, AgentToolResolver toolResolver,
            AgentRequestContext parent, AgentExecutionPolicy policy, AgentExecutionScope scope) {
        Objects.requireNonNull(metadata, "metadata");
        Objects.requireNonNull(operation, "operation");
        Objects.requireNonNull(toolResolver, "toolResolver");
        var effective = executionPolicy(policy);
        return pipeline.execute("sync", metadata, toolResolver, parent, effective, scope, null, lifecycle, run -> {
            var context = run.context();
            var resultRef = new AtomicReference<T>();
            var hasResult = new AtomicBoolean();
            var startPhase = Mono.fromRunnable(run::startLifecycle).subscribeOn(Schedulers.boundedElastic());
            var workPhase = Mono.fromRunnable(() -> executeSyncWork(operation, run, resultRef, hasResult))
                .subscribeOn(Schedulers.boundedElastic());
            Mono<T> finalizePhase = Mono.defer(() -> run.finishLifecycle(null)
                .then(Mono.defer(() -> hasResult.get() ? Mono.justOrEmpty(resultRef.get()) : Mono.empty())));
            return startPhase.then(workPhase).then(finalizePhase).flux();
        }).singleOrEmpty().block();
    }

    AgentClient.Answer managedAnswer(AgentRequest request, AgentClientConfig config,
            Supplier<? extends AgentExecutionLifecycle<AgentClient.Answer>> lifecycle, AgentChildInvoker invoker,
            java.util.function.BiFunction<AgentRequestContext, java.util.List<org.springframework.ai.chat.messages.Message>, AgentClient.Answer> modelCall) {
        return answerPipeline.executeSync(request, config, lifecycle, invoker, modelCall);
    }

    Flux<AgentStreamEvent> streamAnswer(AgentRequest request, AgentClientConfig config,
            Supplier<? extends AgentExecutionLifecycle<AgentClient.Answer>> lifecycle, AgentChildInvoker invoker,
            ManagedToolCalls tools,
            java.util.function.BiFunction<AgentRequestContext, java.util.List<org.springframework.ai.chat.messages.Message>, Flux<AgentStreamEvent>> deltaStream,
            Function<AgentRequestContext, AgentClient.Answer> finalizeCandidate) {
        return answerPipeline.executeStream(request, config, lifecycle, invoker, tools, deltaStream, finalizeCandidate);
    }

    ObservationRegistry observations() {
        return observations;
    }

    AgentExecutionPolicy effectivePolicy(AgentExecutionPolicy policy) {
        return executionPolicy(policy);
    }

    AgentExecution startExecution(String mode, ExecutionMetadata metadata, AgentRequestContext parent,
            reactor.util.context.ContextView contextView, Observation callerObservation) {
        return new AgentExecution(mode, observations,
                parent == null ? contextView.getOrDefault(ObservationThreadLocalAccessor.KEY,
                        observations.getCurrentObservation() == null ? callerObservation
                                : observations.getCurrentObservation())
                        : parent.observation(),
                metadata, events, parent == null ? null : parent.executionContext(), metrics);
    }

    AgentRequestContext createContext(AgentExecution execution, AgentToolResolver toolResolver) {
        return new AgentRequestContext(execution.context(), toolResolver, json, execution.events(), toolResultPolicy,
                execution.observation(), execution);
    }

    AgentExecutionException wrapFailure(Throwable error, AgentRequestContext context) {
        return error instanceof AgentExecutionException failure && failure.executionId().equals(context.executionId())
                ? failure : new AgentExecutionException(context.executionId(), context.evidence(), error);
    }

    private AgentExecutionPolicy executionPolicy(AgentExecutionPolicy policy) {
        return new AgentExecutionPolicy(properties.executionTimeout(), properties.streamIdleTimeout(), limits)
            .restrict(policy);
    }

    private static <T> Flux<T> invokeStream(Function<AgentRequestContext, Flux<T>> operation,
            AgentRequestContext context, Observation observation) {
        try {
            context.ensureActive();
            return ManagedExecutionPipeline.invoke(observation, () -> operation.apply(context));
        }
        catch (RuntimeException error) {
            if (context.inactive() && ManagedExecutionPipeline.isCancellationLike(error)) {
                return Flux.empty();
            }
            throw error;
        }
    }

    private static <T> void executeSyncWork(Function<AgentRequestContext, T> operation,
            ManagedExecutionPipeline.ExecutionRun<T> run, AtomicReference<T> resultRef, AtomicBoolean hasResult) {
        var context = run.context();
        try {
            context.ensureActive();
            T value = ManagedExecutionPipeline.invoke(run.execution().observation(), () -> operation.apply(context));
            if (value != null) {
                context.recordResult(value);
                resultRef.set(value);
                hasResult.set(true);
                run.notifyResult(value);
            }
        }
        catch (RuntimeException error) {
            if (context.inactive() && ManagedExecutionPipeline.isCancellationLike(error)) {
                return;
            }
            throw error;
        }
    }

}
