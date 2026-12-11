package quick.start.boot.agentplatform.springai;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Supplier;
import org.springframework.ai.chat.messages.Message;
import quick.start.boot.agentplatform.springai.ManagedExecutionPipeline.ExecutionRun;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/** 文本问答执行管道：在统一治理框架内持有候选 Complete，并在清理与可选历史提交完成后交付终态。 */
final class AnswerExecutionPipeline {

    private final AgentRequestExecutor executor;

    private final ManagedExecutionPipeline pipeline;

    AnswerExecutionPipeline(AgentRequestExecutor executor, ManagedExecutionPipeline pipeline) {
        this.executor = executor;
        this.pipeline = pipeline;
    }

    AgentClient.Answer executeSync(AgentRequest request, AgentClientConfig config,
            Supplier<? extends AgentExecutionLifecycle<AgentClient.Answer>> lifecycle, AgentChildInvoker invoker,
            BiFunction<AgentRequestContext, List<Message>, AgentClient.Answer> modelCall) {
        var policy = executor.effectivePolicy(config.executionPolicy().restrict(request.executionPolicy()));
        var stream = run("sync", request, config, lifecycle, policy, null,
                (context, history) -> Mono.fromCallable(() -> {
                    context.childInvoker(invoker);
                    return modelCall.apply(context, history);
                }).subscribeOn(Schedulers.boundedElastic()), (context, history) -> Flux.empty(), null);
        return stream.ofType(AgentStreamEvent.Complete.class)
            .map(AgentStreamEvent.Complete::result)
            .singleOrEmpty()
            .block();
    }

    Flux<AgentStreamEvent> executeStream(AgentRequest request, AgentClientConfig config,
            Supplier<? extends AgentExecutionLifecycle<AgentClient.Answer>> lifecycle, AgentChildInvoker invoker,
            ManagedToolCalls tools, BiFunction<AgentRequestContext, List<Message>, Flux<AgentStreamEvent>> deltaStream,
            Function<AgentRequestContext, AgentClient.Answer> finalizeCandidate) {
        var policy = executor.effectivePolicy(config.executionPolicy().restrict(request.executionPolicy()));
        return run("stream", request, config, lifecycle, policy, tools,
                (context, history) -> Mono.fromCallable(() -> finalizeCandidate.apply(context)), (context, history) -> {
                    context.childInvoker(invoker);
                    return deltaStream.apply(context, history);
                }, policy.streamIdleTimeout());
    }

    private Flux<AgentStreamEvent> run(String mode, AgentRequest request, AgentClientConfig config,
            Supplier<? extends AgentExecutionLifecycle<AgentClient.Answer>> lifecycle, AgentExecutionPolicy policy,
            ManagedToolCalls tools,
            BiFunction<AgentRequestContext, List<Message>, Mono<AgentClient.Answer>> candidateProducer,
            BiFunction<AgentRequestContext, List<Message>, Flux<AgentStreamEvent>> deltaProducer,
            Duration streamIdleTimeout) {
        return pipeline.execute(mode, request.metadata(), config.toolResolver(), null, policy, request.executionScope(),
                tools, lifecycle, run -> assembleAnswer(request, config.answerHistory(), run, candidateProducer,
                        deltaProducer, streamIdleTimeout));
    }

    private Flux<AgentStreamEvent> assembleAnswer(AgentRequest request, AgentAnswerHistory history,
            ExecutionRun<AgentClient.Answer> run,
            BiFunction<AgentRequestContext, List<Message>, Mono<AgentClient.Answer>> candidateProducer,
            BiFunction<AgentRequestContext, List<Message>, Flux<AgentStreamEvent>> deltaProducer,
            Duration streamIdleTimeout) {
        var sessionRef = new AtomicReference<AgentAnswerHistory.Session>();
        var candidateRef = new AtomicReference<AgentClient.Answer>();

        var startPhase = Mono.fromRunnable(() -> begin(request, history, run, sessionRef))
            .subscribeOn(Schedulers.boundedElastic());

        var contentPhase = Flux.defer(() -> contentEvents(run, sessionRef, candidateRef, candidateProducer,
                deltaProducer, streamIdleTimeout));

        var finalizePhase = Mono
            .defer(() -> run.finishLifecycle(() -> commitHistory(sessionRef, candidateRef, run.context()))
                .then(Mono.fromSupplier(() -> (AgentStreamEvent) new AgentStreamEvent.Complete(
                        Objects.requireNonNull(candidateRef.get(), "missing final answer candidate")))));

        return startPhase.thenMany(contentPhase).concatWith(finalizePhase);
    }

    private static void begin(AgentRequest request, AgentAnswerHistory history, ExecutionRun<AgentClient.Answer> run,
            AtomicReference<AgentAnswerHistory.Session> sessionRef) {
        run.startLifecycle();
        if (history != null) {
            var session = Objects.requireNonNull(history.open(request, run.context().preparation()),
                    "history session returned null");
            sessionRef.set(session);
        }
        run.context().ensureActive();
    }

    private static Flux<AgentStreamEvent> contentEvents(ExecutionRun<AgentClient.Answer> run,
            AtomicReference<AgentAnswerHistory.Session> sessionRef, AtomicReference<AgentClient.Answer> candidateRef,
            BiFunction<AgentRequestContext, List<Message>, Mono<AgentClient.Answer>> candidateProducer,
            BiFunction<AgentRequestContext, List<Message>, Flux<AgentStreamEvent>> deltaProducer,
            Duration streamIdleTimeout) {
        var context = run.context();
        var observation = run.execution().observation();
        List<Message> history = sessionRef.get() == null ? List.of()
                : List.copyOf(Objects.requireNonNull(sessionRef.get().messages(), "history messages"));
        Flux<AgentStreamEvent> deltas = Flux
            .defer(() -> ManagedExecutionPipeline.invoke(observation, () -> deltaProducer.apply(context, history)))
            .subscribeOn(Schedulers.boundedElastic());
        if (streamIdleTimeout != null) {
            deltas = deltas.timeout(streamIdleTimeout);
        }
        Mono<AgentStreamEvent> evaluateCandidate = Mono
            .defer(() -> ManagedExecutionPipeline.invoke(observation, () -> candidateProducer.apply(context, history)))
            .publishOn(Schedulers.boundedElastic())
            .flatMap(answer -> {
                context.ensureActive();
                candidateRef.set(answer);
                run.notifyResult(answer);
                return Mono.empty();
            });
        return deltas.concatWith(evaluateCandidate);
    }

    private static void commitHistory(AtomicReference<AgentAnswerHistory.Session> sessionRef,
            AtomicReference<AgentClient.Answer> candidateRef, AgentRequestContext context) {
        var answer = Objects.requireNonNull(candidateRef.get(), "missing final answer candidate");
        if (sessionRef.get() != null) {
            sessionRef.get().commit(answer, context.preparation());
        }
    }

}
