package com.example.agentplatform.springai;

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

    public AgentRequestExecutor(AgentToolResolver resolver, ObjectMapper json, AgentProperties properties,
            ObservationRegistry observations) {
        this.resolver = Objects.requireNonNull(resolver, "resolver");
        this.json = Objects.requireNonNull(json, "json");
        this.properties = Objects.requireNonNull(properties, "properties");
        this.observations = Objects.requireNonNull(observations, "observations");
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
        Objects.requireNonNull(operation, "operation");
        Objects.requireNonNull(toolResolver, "toolResolver");
        var execution = new AgentExecution("sync", observations, observations.getCurrentObservation());
        var context = new AgentRequestContext(execution.id(), toolResolver, json);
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
        Objects.requireNonNull(operation, "operation");
        Objects.requireNonNull(toolResolver, "toolResolver");
        return Flux.deferContextual(contextView -> {
            var execution = new AgentExecution("stream", observations,
                    contextView.getOrDefault(ObservationThreadLocalAccessor.KEY, observations.getCurrentObservation()));
            var context = new AgentRequestContext(execution.id(), toolResolver, json);
            long started = System.nanoTime();
            var source = Flux.defer(() -> invoke(operation, context, execution.observation()))
                .timeout(properties.streamIdleTimeout())
                .timeout(Mono.delay(properties.streamMaxDuration()), ignored -> Mono.delay(java.time.Duration
                    .ofNanos(Math.max(0, properties.streamMaxDuration().toNanos() - (System.nanoTime() - started)))));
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
