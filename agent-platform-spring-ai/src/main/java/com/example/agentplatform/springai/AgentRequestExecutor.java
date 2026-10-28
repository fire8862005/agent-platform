package com.example.agentplatform.springai;

import com.example.agentplatform.springai.config.AgentProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.observation.contextpropagation.ObservationThreadLocalAccessor;
import java.util.Objects;
import java.util.function.Function;
import reactor.core.Exceptions;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/** 保留业务操作及返回类型，只增强执行生命周期、超时与本次工具证据。 */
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
        Objects.requireNonNull(operation, "operation");
        var execution = new AgentExecution("sync", observations, observations.getCurrentObservation());
        var context = new AgentRequestContext(execution.id(), resolver, json);
        try {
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
            execution.completed(context.isBlocked(), context.trace());
            return result;
        }
        catch (RuntimeException error) {
            Throwable failure = Exceptions.unwrap(error);
            execution.failed(failure, context.trace());
            throw new AgentExecutionException(execution.id(), context.evidence(), failure);
        }
        catch (Error error) {
            execution.failed(error, context.trace());
            throw error;
        }
    }

    public <T> Flux<T> stream(Function<AgentRequestContext, Flux<T>> operation) {
        Objects.requireNonNull(operation, "operation");
        return Flux.deferContextual(contextView -> {
            var execution = new AgentExecution("stream", observations,
                    contextView.getOrDefault(ObservationThreadLocalAccessor.KEY, observations.getCurrentObservation()));
            var context = new AgentRequestContext(execution.id(), resolver, json);
            long started = System.nanoTime();
            return Flux.defer(() -> invoke(operation, context, execution.observation()))
                .timeout(properties.streamIdleTimeout())
                .timeout(Mono.delay(properties.streamMaxDuration()),
                        ignored -> Mono.delay(java.time.Duration.ofNanos(
                                Math.max(0, properties.streamMaxDuration().toNanos() - (System.nanoTime() - started)))))
                .doOnComplete(() -> execution.completed(context.isBlocked(), context.trace()))
                .onErrorMap(error -> {
                    execution.failed(error, context.trace());
                    return new AgentExecutionException(execution.id(), context.evidence(), error);
                })
                .doFinally(signal -> {
                    if (signal == reactor.core.publisher.SignalType.CANCEL) {
                        execution.cancelled(context.trace());
                    }
                })
                .contextWrite(ctx -> ctx.put(ObservationThreadLocalAccessor.KEY, execution.observation()));
        }).subscribeOn(Schedulers.boundedElastic());
    }

    private <T> T invoke(Function<AgentRequestContext, T> operation, AgentRequestContext context,
            Observation observation) {
        try (var scope = observation.openScope()) {
            return operation.apply(context);
        }
    }

}
