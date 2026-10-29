package com.example.agentplatform.springai;

import com.example.agentplatform.core.ExecutionMetadata;
import com.example.agentplatform.core.ExecutionEventSink;
import com.example.agentplatform.springai.config.AgentProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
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
        this.resolver = Objects.requireNonNull(resolver, "resolver");
        this.json = Objects.requireNonNull(json, "json");
        this.properties = Objects.requireNonNull(properties, "properties");
        this.observations = Objects.requireNonNull(observations, "observations");
        this.events = Objects.requireNonNull(events, "events");
        this.limits = Objects.requireNonNull(limits, "limits");
        this.toolResultPolicy = Objects.requireNonNull(toolResultPolicy, "toolResultPolicy");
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
        Objects.requireNonNull(metadata, "metadata");
        Objects.requireNonNull(operation, "operation");
        Objects.requireNonNull(toolResolver, "toolResolver");
        var execution = new AgentExecution("sync", observations, observations.getCurrentObservation(), metadata,
                events);
        var context = new AgentRequestContext(execution.context(), toolResolver, json, execution.events(),
                toolResultPolicy);
        var scope = lifecycle == null ? null : new AgentLifecycleScope<T>(lifecycle);
        try {
            if (scope != null) {
                scope.start(context);
            }
            T result;
            if (properties.callTimeout().isZero()) {
                result = invoke(operation, context, execution.observation());
            }
            else {
                // 启用同步截止时间时隔离阻塞调用；取消/中断不代表下游操作已回滚。
                result = Mono.fromCallable(() -> invoke(operation, context, execution.observation()))
                    .subscribeOn(Schedulers.boundedElastic())
                    .timeout(properties.callTimeout())
                    .block();
            }
            if (scope != null) {
                scope.result(result);
                scope.complete();
            }
            execution.completed(context.isBlocked(), context.trace());
            return result;
        }
        catch (RuntimeException error) {
            Throwable failure = Exceptions.unwrap(error);
            var wrapped = failure(failure, context);
            if (scope != null) {
                scope.fail(wrapped);
            }
            execution.failed(failure, context.trace());
            throw wrapped;
        }
        catch (Error error) {
            if (scope != null) {
                scope.fail(error);
            }
            execution.failed(error, context.trace());
            throw error;
        }
        finally {
            context.end();
        }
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
        return governed(metadata, operation, lifecycle, toolResolver, parent, "stream", properties.streamMaxDuration(),
                properties.streamIdleTimeout());
    }

    <T> T managedCall(ExecutionMetadata metadata, Function<AgentRequestContext, T> operation,
            Supplier<? extends AgentExecutionLifecycle<T>> lifecycle, AgentToolResolver toolResolver,
            AgentRequestContext parent) {
        var duration = properties.callTimeout().isZero() ? properties.streamMaxDuration() : properties.callTimeout();
        return governed(metadata, context -> Mono.fromCallable(() -> operation.apply(context)).flux(), lifecycle,
                toolResolver, parent, "sync", duration, duration)
            .single()
            .block();
    }

    private <T> Flux<T> governed(ExecutionMetadata metadata, Function<AgentRequestContext, Flux<T>> operation,
            Supplier<? extends AgentExecutionLifecycle<T>> lifecycle, AgentToolResolver toolResolver,
            AgentRequestContext parent, String mode, java.time.Duration maxDuration, java.time.Duration idleTimeout) {
        Objects.requireNonNull(metadata, "metadata");
        Objects.requireNonNull(operation, "operation");
        Objects.requireNonNull(toolResolver, "toolResolver");
        return Flux.deferContextual(contextView -> {
            if (parent != null)
                parent.ensureActive();
            var execution = new AgentExecution(mode, observations,
                    contextView.getOrDefault(ObservationThreadLocalAccessor.KEY, observations.getCurrentObservation()),
                    metadata, events, parent == null ? null : parent.executionContext());
            var context = new AgentRequestContext(execution.context(), toolResolver, json, execution.events(),
                    toolResultPolicy);
            context.govern(parent, maxDuration, limits);
            long started = System.nanoTime();
            var source = Flux.defer(() -> invoke(operation, context, execution.observation()))
                // 在 timeout 上游异步订阅；阻塞式构建/同步模型不得卡住计时器注册。
                .subscribeOn(Schedulers.boundedElastic())
                .timeout(idleTimeout)
                .timeout(Mono.delay(maxDuration), ignored -> Mono.delay(java.time.Duration
                    .ofNanos(Math.max(0, maxDuration.toNanos() - (System.nanoTime() - started)))));
            if (parent != null) {
                source = source.timeout(Mono.delay(context.remaining()), ignored -> Mono.delay(context.remaining()))
                    .takeUntilOther(parent.termination()
                        .then(Mono.error(new java.util.concurrent.CancellationException("parent execution ended"))));
            }
            if (lifecycle != null) {
                var values = source;
                source = Flux.usingWhen(Mono.fromSupplier(() -> new AgentLifecycleScope<T>(lifecycle)),
                        scope -> Mono.fromRunnable(() -> scope.start(context))
                            .thenMany(values)
                            .publishOn(Schedulers.boundedElastic())
                            .doOnNext(scope::result)
                            .onErrorMap(error -> failure(error, context)),
                        scope -> Mono.fromRunnable(() -> {
                            try {
                                scope.complete();
                            }
                            catch (RuntimeException | Error error) {
                                var failure = failure(error, context);
                                scope.fail(failure);
                                throw failure;
                            }
                        }).subscribeOn(Schedulers.boundedElastic()),
                        (scope, error) -> Mono.fromRunnable(() -> scope.fail(failure(error, context)))
                            .subscribeOn(Schedulers.boundedElastic()),
                        scope -> Mono.fromRunnable(scope::cancel).subscribeOn(Schedulers.boundedElastic()));
            }
            return source.doOnComplete(() -> execution.completed(context.isBlocked(), context.trace()))
                .onErrorMap(error -> {
                    execution.failed(error instanceof AgentExecutionException failure ? failure.getCause() : error,
                            context.trace());
                    return failure(error, context);
                })
                .doFinally(signal -> {
                    context.end();
                    if (signal == reactor.core.publisher.SignalType.CANCEL) {
                        execution.cancelled(context.trace());
                    }
                })
                .contextWrite(ctx -> ctx.put(ObservationThreadLocalAccessor.KEY, execution.observation()));
        }).subscribeOn(Schedulers.boundedElastic());
    }

    AgentToolResolver defaultToolResolver() {
        return resolver;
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
