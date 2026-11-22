package quick.start.boot.agentplatform.springai;

import quick.start.boot.agentplatform.core.ExecutionMetadata;
import quick.start.boot.agentplatform.core.ExecutionEventSink;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import tools.jackson.databind.ObjectMapper;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.observation.contextpropagation.ObservationThreadLocalAccessor;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Supplier;
import reactor.core.Exceptions;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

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
        var effective = executionPolicy(policy);
        return governed(metadata, operation, lifecycle, toolResolver, parent, "stream", effective,
                effective.streamIdleTimeout(), scope, tools);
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
        var effective = executionPolicy(policy);
        return governed(metadata, context -> Mono.justOrEmpty(operation.apply(context)).flux(), lifecycle, toolResolver,
                parent, "sync", effective, effective.executionTimeout(), scope, null)
            .singleOrEmpty()
            .block();
    }

    private AgentExecutionPolicy executionPolicy(AgentExecutionPolicy policy) {
        return new AgentExecutionPolicy(properties.executionTimeout(), properties.streamIdleTimeout(), limits)
            .restrict(policy);
    }

    private <T> Flux<T> governed(ExecutionMetadata metadata, Function<AgentRequestContext, Flux<T>> operation,
            Supplier<? extends AgentExecutionLifecycle<T>> lifecycle, AgentToolResolver toolResolver,
            AgentRequestContext parent, String mode, AgentExecutionPolicy policy, java.time.Duration idleTimeout,
            AgentExecutionScope scope, ManagedToolCalls tools) {
        Objects.requireNonNull(metadata, "metadata");
        Objects.requireNonNull(operation, "operation");
        Objects.requireNonNull(toolResolver, "toolResolver");
        var callerObservation = observations.getCurrentObservation();
        return Flux.using(() -> parent == null && scope != null ? scope.enter() : (Runnable) () -> {
        }, lease -> Flux.deferContextual(contextView -> {
            if (parent != null)
                parent.ensureActive();
            // 子执行观测显式跟随父执行，避免异步线程中的 NOOP 覆盖关联。
            var execution = new AgentExecution(mode, observations,
                    parent == null ? contextView.getOrDefault(ObservationThreadLocalAccessor.KEY,
                            observations.getCurrentObservation() == null ? callerObservation
                                    : observations.getCurrentObservation())
                            : parent.observation(),
                    metadata, events, parent == null ? null : parent.executionContext(), metrics);
            var context = new AgentRequestContext(execution.context(), toolResolver, json, execution.events(),
                    toolResultPolicy, execution.observation(), execution);
            context.govern(parent, policy.executionTimeout(), policy.limits(), scope, tools);
            var source = executionSource(operation, execution.observation(), context, parent, policy.executionTimeout(),
                    idleTimeout);
            source = withLifecycle(source, lifecycle, context);
            return observeTermination(source, context, execution);
        }), Runnable::run).subscribeOn(Schedulers.boundedElastic());
    }

    private <T> Flux<T> executionSource(Function<AgentRequestContext, Flux<T>> operation, Observation observation,
            AgentRequestContext context, AgentRequestContext parent, java.time.Duration maxDuration,
            java.time.Duration idleTimeout) {
        long started = System.nanoTime();
        var source = Flux.defer(() -> {
            try {
                context.ensureActive();
                return invoke(operation, context, observation);
            }
            catch (RuntimeException error) {
                if (context.inactive() && cancellation(error)) {
                    return Flux.empty();
                }
                throw error;
            }
        })
            .doOnNext(context::recordResult)
            // 在 timeout 上游异步订阅；阻塞式构建/同步模型不得卡住计时器注册。
            .subscribeOn(Schedulers.boundedElastic())
            .timeout(idleTimeout)
            .timeout(Mono.delay(maxDuration), ignored -> Mono
                .delay(java.time.Duration.ofNanos(Math.max(0, maxDuration.toNanos() - (System.nanoTime() - started)))));
        if (parent != null) {
            source = source.timeout(Mono.delay(context.remaining()), ignored -> Mono.delay(context.remaining()))
                // takeUntilOther 的错误分支只转发错误，不取消主订阅；用带 fallback 的 timeout
                // 先取消实际上游，再传递父级终止原因。
                .timeout(parent.termination().thenReturn(0L), ignored -> parent.termination().thenReturn(0L),
                        Flux.error(new java.util.concurrent.CancellationException("parent execution ended")));
        }
        return context.guardScope(source).doOnError(context::abort).doOnCancel(() -> context.abort(null));
    }

    private <T> Flux<T> withLifecycle(Flux<T> source, Supplier<? extends AgentExecutionLifecycle<T>> lifecycle,
            AgentRequestContext context) {
        if (lifecycle != null) {
            var values = source;
            source = Flux.usingWhen(Mono.fromSupplier(() -> new AgentLifecycleScope<T>(lifecycle)),
                    scope -> Mono.fromRunnable(() -> {
                        context.onPrepared(result -> scope.prepared(result, context.preparation()));
                        scope.start(context);
                    })
                        .thenMany(values)
                        .publishOn(Schedulers.boundedElastic())
                        .doOnNext(scope::result)
                        .doOnError(context::abort)
                        .onErrorMap(error -> failure(error, context)),
                    scope -> Mono.fromRunnable(() -> {
                        try {
                            context.preparation().prepareCompletion();
                            scope.complete();
                            context.completeResources();
                        }
                        catch (RuntimeException | Error error) {
                            context.abort(error);
                            var failure = failure(error, context);
                            scope.fail(failure);
                            throw failure;
                        }
                    }).subscribeOn(Schedulers.boundedElastic()), (scope, error) -> Mono.fromRunnable(() -> {
                        context.abort(error);
                        if (cancelled(error)) {
                            scope.cancel();
                        }
                        else {
                            scope.fail(failure(error, context));
                        }
                    }).subscribeOn(Schedulers.boundedElastic()),
                    scope -> Mono.fromRunnable(scope::cancel).subscribeOn(Schedulers.boundedElastic()));
        }
        else {
            source = source.doOnComplete(() -> context.preparation().prepareCompletion())
                .doOnComplete(context::completeResources);
        }
        return source;
    }

    private <T> Flux<T> observeTermination(Flux<T> source, AgentRequestContext context, AgentExecution execution) {
        // 必须位于 usingWhen 外：先标记终止/取消资源，再等待用户回调锁完成清理。
        return source.doOnCancel(() -> context.abort(null))
            .doOnError(context::abort)
            .doOnComplete(() -> execution.completed(context.isBlocked(), context.trace(), context.toolCallCount()))
            .onErrorMap(error -> {
                if (cancelled(error)) {
                    execution.cancelled(context.trace(), context.toolCallCount());
                }
                else {
                    execution.failed(error instanceof AgentExecutionException failure ? failure.getCause() : error,
                            context.trace(), context.toolCallCount());
                }
                return failure(error, context);
            })
            .doFinally(signal -> {
                context.end();
                if (signal == reactor.core.publisher.SignalType.CANCEL) {
                    execution.cancelled(context.trace(), context.toolCallCount());
                }
            })
            .contextWrite(ctx -> ctx.put(ObservationThreadLocalAccessor.KEY, execution.observation()));
    }

    private boolean cancelled(Throwable error) {
        return error instanceof java.util.concurrent.CancellationException || error instanceof AgentExecutionException
                && error.getCause() instanceof java.util.concurrent.CancellationException;
    }

    private boolean cancellation(Throwable error) {
        Throwable cause = Exceptions.unwrap(error);
        while (cause != null) {
            if (cause instanceof java.util.concurrent.CancellationException || cause instanceof InterruptedException
                    || cause instanceof java.util.concurrent.TimeoutException) {
                return true;
            }
            cause = cause.getCause();
        }
        return false;
    }

    private AgentExecutionException failure(Throwable error, AgentRequestContext context) {
        return error instanceof AgentExecutionException failure && failure.executionId().equals(context.executionId())
                ? failure : new AgentExecutionException(context.executionId(), context.evidence(), error);
    }

    private <T> T invoke(Function<AgentRequestContext, T> operation, AgentRequestContext context,
            Observation observation) {
        try (var scope = observation.openScope()) {
            return operation.apply(context);
        }
    }

}
