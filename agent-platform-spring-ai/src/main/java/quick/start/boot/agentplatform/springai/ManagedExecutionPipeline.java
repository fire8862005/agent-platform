package quick.start.boot.agentplatform.springai;

import io.micrometer.observation.Observation;
import io.micrometer.observation.contextpropagation.ObservationThreadLocalAccessor;
import java.time.Duration;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Supplier;
import quick.start.boot.agentplatform.core.ExecutionMetadata;
import reactor.core.Exceptions;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/** 统一的受管执行治理管道：文本、原生和结构化入口共用同一绝对期限、失败收尾边界、取消封闭与终态协调。 */
final class ManagedExecutionPipeline {

    private final AgentRequestExecutor executor;

    ManagedExecutionPipeline(AgentRequestExecutor executor) {
        this.executor = executor;
    }

    <E, L> Flux<E> execute(String mode, ExecutionMetadata metadata, AgentToolResolver toolResolver,
            AgentRequestContext parent, AgentExecutionPolicy policy, AgentExecutionScope scope, ManagedToolCalls tools,
            Supplier<? extends AgentExecutionLifecycle<L>> lifecycleFactory, Function<ExecutionRun<L>, Flux<E>> body) {
        var callerObservation = executor.observations().getCurrentObservation();
        return Flux.using(() -> parent == null && scope != null ? scope.enter() : (Runnable) () -> {
        }, lease -> Flux.deferContextual(contextView -> {
            if (parent != null) {
                parent.ensureActive();
            }
            var execution = executor.startExecution(mode, metadata, parent, contextView, callerObservation);
            var context = executor.createContext(execution, toolResolver);
            context.govern(parent, policy.executionTimeout(), policy.limits(), scope, tools);
            var lifecycle = lifecycleFactory == null ? null : new AgentLifecycleScope<>(lifecycleFactory);
            var run = new ExecutionRun<>(context, execution, lifecycle);
            var terminalFailure = new AtomicReference<AgentExecutionException>();
            var delivered = new AtomicBoolean();
            long started = System.nanoTime();
            // 普通业务异常的准备资源清理与失败回调放在同一绝对期限内执行；超时或取消则立即解耦异步收尾。
            Flux<E> pipeline = body.apply(run)
                .onErrorResume(
                        error -> handleInnerFailure(error, context, execution, lifecycle, terminalFailure, delivered));
            pipeline = applyDeadlines(pipeline, context, execution, parent, started, policy.executionTimeout(),
                    terminalFailure, delivered);
            return attachOuterTermination(pipeline, context, execution, lifecycle, terminalFailure, delivered);
        }), Runnable::run).subscribeOn(Schedulers.boundedElastic());
    }

    static <T> T invoke(Observation observation, Supplier<T> supplier) {
        try (var scope = observation.openScope()) {
            return supplier.get();
        }
    }

    static boolean isCancellationLike(Throwable error) {
        Throwable cause = Exceptions.unwrap(error);
        while (cause != null) {
            if (cause instanceof CancellationException || cause instanceof InterruptedException
                    || cause instanceof TimeoutException) {
                return true;
            }
            cause = cause.getCause();
        }
        return false;
    }

    private <E, L> Flux<E> handleInnerFailure(Throwable error, AgentRequestContext context, AgentExecution execution,
            AgentLifecycleScope<L> lifecycle, AtomicReference<AgentExecutionException> terminalFailure,
            AtomicBoolean delivered) {
        Throwable unwrapped = Exceptions.unwrap(error);
        if (isCause(unwrapped, CancellationException.class)) {
            return Flux.error(unwrapped);
        }
        var wrapped = executor.wrapFailure(unwrapped, context);
        Throwable cause = wrapped.getCause() != null ? wrapped.getCause() : unwrapped;
        if (isCause(unwrapped, TimeoutException.class)) {
            execution.failed(cause, context.trace(), context.toolCallCount());
            context.end();
            return Flux.error(wrapped);
        }
        terminalFailure.compareAndSet(null, wrapped);
        execution.failed(cause, context.trace(), context.toolCallCount());
        context.end();
        return Mono.<E>fromCallable(() -> {
            context.abort(unwrapped, delivered);
            if (lifecycle != null) {
                lifecycle.fail(wrapped, delivered);
            }
            throw wrapped;
        }).subscribeOn(Schedulers.boundedElastic()).flux();
    }

    private <E> Flux<E> applyDeadlines(Flux<E> pipeline, AgentRequestContext context, AgentExecution execution,
            AgentRequestContext parent, long started, Duration maxDuration,
            AtomicReference<AgentExecutionException> terminalFailure, AtomicBoolean delivered) {
        Runnable markTimedOut = () -> {
            var timeout = new TimeoutException("execution deadline exceeded");
            if (terminalFailure.get() == null) {
                execution.failed(timeout, context.trace(), context.toolCallCount());
            }
            context.end();
            abortAsync(context, timeout, delivered);
        };
        Flux<E> guarded = pipeline.timeout(Mono.delay(maxDuration).doOnNext(ignored -> markTimedOut.run()),
                ignored -> Mono
                    .delay(Duration.ofNanos(Math.max(0, maxDuration.toNanos() - (System.nanoTime() - started))))
                    .doOnNext(tick -> markTimedOut.run()));
        if (parent != null) {
            guarded = guarded
                .timeout(Mono.delay(context.remaining()).doOnNext(ignored -> markTimedOut.run()),
                        ignored -> Mono.delay(context.remaining()).doOnNext(tick -> markTimedOut.run()))
                .timeout(parent.termination().thenReturn(0L), ignored -> parent.termination().thenReturn(0L),
                        Flux.error(new CancellationException("parent execution ended")));
        }
        return context.guardScope(guarded);
    }

    private <E, L> Flux<E> attachOuterTermination(Flux<E> pipeline, AgentRequestContext context,
            AgentExecution execution, AgentLifecycleScope<L> lifecycle,
            AtomicReference<AgentExecutionException> terminalFailure, AtomicBoolean delivered) {
        return pipeline
            .onErrorMap(error -> handleOuterFailure(error, context, execution, lifecycle, terminalFailure, delivered))
            .doOnCancel(() -> handleCancel(context, execution, lifecycle, terminalFailure, delivered))
            .doFinally(signal -> context.end())
            .contextWrite(ctx -> ctx.put(ObservationThreadLocalAccessor.KEY, execution.observation()));
    }

    private <L> Throwable handleOuterFailure(Throwable error, AgentRequestContext context, AgentExecution execution,
            AgentLifecycleScope<L> lifecycle, AtomicReference<AgentExecutionException> terminalFailure,
            AtomicBoolean delivered) {
        delivered.set(true);
        Throwable unwrapped = Exceptions.unwrap(error);
        AgentExecutionException primary = terminalFailure.get();
        if (primary != null) {
            if (unwrapped != primary) {
                ExecutionFailures.suppress(primary, unwrapped);
                abortAsync(context, null, delivered);
                if (lifecycle != null) {
                    lifecycle.failAsync(primary, delivered);
                }
            }
            return primary;
        }
        if (isCause(unwrapped, CancellationException.class)) {
            handleCancel(context, execution, lifecycle, terminalFailure, delivered);
            return executor.wrapFailure(unwrapped, context);
        }
        var wrapped = executor.wrapFailure(unwrapped, context);
        Throwable cause = wrapped.getCause() != null ? wrapped.getCause() : unwrapped;
        context.end();
        execution.failed(cause, context.trace(), context.toolCallCount());
        abortAsync(context, cause, delivered);
        if (lifecycle != null) {
            lifecycle.failAsync(wrapped, delivered);
        }
        return wrapped;
    }

    private <L> void handleCancel(AgentRequestContext context, AgentExecution execution,
            AgentLifecycleScope<L> lifecycle, AtomicReference<AgentExecutionException> terminalFailure,
            AtomicBoolean delivered) {
        delivered.set(true);
        context.end();
        execution.cancelled(context.trace(), context.toolCallCount());
        abortAsync(context, null, delivered);
        if (lifecycle != null) {
            AgentExecutionException primary = terminalFailure.get();
            if (primary != null) {
                lifecycle.failAsync(primary, delivered);
            }
            else {
                lifecycle.cancelAsync();
            }
        }
    }

    private static void abortAsync(AgentRequestContext context, Throwable cause, AtomicBoolean delivered) {
        Schedulers.boundedElastic().schedule(() -> context.abort(cause, delivered));
    }

    private static boolean isCause(Throwable error, Class<? extends Throwable> type) {
        return type.isInstance(error)
                || error instanceof AgentExecutionException failure && type.isInstance(failure.getCause());
    }

    static final class ExecutionRun<L> {

        private final AgentRequestContext context;

        private final AgentExecution execution;

        private final AgentLifecycleScope<L> lifecycle;

        ExecutionRun(AgentRequestContext context, AgentExecution execution, AgentLifecycleScope<L> lifecycle) {
            this.context = context;
            this.execution = execution;
            this.lifecycle = lifecycle;
        }

        AgentRequestContext context() {
            return context;
        }

        AgentExecution execution() {
            return execution;
        }

        void startLifecycle() {
            context.ensureActive();
            if (lifecycle != null) {
                context.onPrepared(result -> lifecycle.prepared(result, context.preparation()));
                lifecycle.start(context);
            }
            context.ensureActive();
        }

        void notifyResult(L value) {
            context.ensureActive();
            if (lifecycle != null) {
                lifecycle.result(value);
            }
        }

        Mono<Void> finishLifecycle(Runnable beforeComplete) {
            return context.drainRootTools().then(Mono.<Void>fromRunnable(() -> {
                context.ensureActive();
                context.preparation().prepareCompletion();
                context.ensureActive();
                if (beforeComplete != null) {
                    beforeComplete.run();
                    context.ensureActive();
                }
                if (lifecycle != null) {
                    lifecycle.complete(context);
                }
                context.completeResources();
                context.ensureActive();
                execution.completed(context.isBlocked(), context.trace(), context.toolCallCount());
            }).subscribeOn(Schedulers.boundedElastic()));
        }

    }

}
