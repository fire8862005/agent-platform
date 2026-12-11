package quick.start.boot.agentplatform.state;

import java.util.List;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import quick.start.boot.agentplatform.springai.AgentClient;
import quick.start.boot.agentplatform.springai.AgentContentFormat;
import quick.start.boot.agentplatform.springai.AgentStreamEvent;
import quick.start.boot.agentplatform.springai.AgentStreamExecution;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.core.scheduler.Schedulers;

/**
 * 将任务认领、Agent 流式事件、工具排空和成功后的持久化收尾统一编排。
 */
public final class TaskRunStreamSupport<S> {

    private static final Logger log = LoggerFactory.getLogger(TaskRunStreamSupport.class);

    private final TaskRunStore<S> store;

    private final TaskRunLifecycle<S> lifecycle;

    private final String leaseOwner;

    private final Duration leaseLifetime;

    /** 开启存储租约和自动续租，业务无需为每条流维护定时器。 */
    public TaskRunStreamSupport(TaskRunStore<S> store, String owner, Duration lifetime) {
        this.store = Objects.requireNonNull(store, "store");
        lifecycle = new TaskRunLifecycle<>(store);
        leaseOwner = Objects.requireNonNull(owner, "owner");
        leaseLifetime = Objects.requireNonNull(lifetime, "lifetime");
        if (owner.isBlank() || owner.length() > 128 || lifetime.toMillis() < 3)
            throw new IllegalArgumentException("valid owner and lease lifetime of at least 3ms are required");
    }

    /** 可信入口选择中断处置，存储再次验证租约到期和版本；不执行模型或业务副作用。 */
    public TaskRunSnapshot<S> recoverExpired(TaskKey key, Function<TaskRunSnapshot<S>, Update<S>> decision) {
        Objects.requireNonNull(decision, "decision");
        var observed = lifecycle.load(key);
        return store.recover(key,
                command(observed, Objects.requireNonNull(decision.apply(observed), "recovery decision")));
    }

    /**
     * 以订阅时认领的 RUNNING 快照启动一次 managed execution；完成决定只在工具排空后提交。
     */
    public Flux<AgentStreamEvent> stream(TaskKey key, Function<TaskRunSnapshot<S>, Update<S>> start,
            Function<TaskRunSnapshot<S>, ManagedExecution> agent,
            BiFunction<TaskRunSnapshot<S>, AgentClient.Answer, Update<S>> completion,
            TerminationPolicy<S> termination) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(start, "start");
        return runManaged(key, () -> {
            var observed = lifecycle.load(key);
            if (observed.status() == TaskRunStatus.RUNNING)
                throw new IllegalStateException("task run is already running");
            var update = Objects.requireNonNull(start.apply(observed), "start decision");
            if (update.status() != TaskRunStatus.RUNNING)
                throw new IllegalStateException("stream start must transition task run to RUNNING");
            return store.claim(key, command(observed, update), leaseOwner, leaseLifetime);
        }, agent, completion, termination);
    }

    /** 输入 CAS 成功后才创建 managed execution，并复用统一的终止编排。 */
    public Flux<AgentStreamEvent> resumeInput(TaskKey key, String interactionId,
            Function<TaskRunSnapshot<S>, S> nextState, String eventType, String eventPayload,
            Function<TaskRunSnapshot<S>, ManagedExecution> agent,
            BiFunction<TaskRunSnapshot<S>, AgentClient.Answer, Update<S>> completion,
            TerminationPolicy<S> termination) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(nextState, "nextState");
        return runManaged(key, () -> lifecycle.claimInput(key, interactionId, nextState, eventType, eventPayload,
                leaseOwner, leaseLifetime), agent, completion, termination);
    }

    private Flux<AgentStreamEvent> runManaged(TaskKey key, Supplier<TaskRunSnapshot<S>> claim,
            Function<TaskRunSnapshot<S>, ManagedExecution> agent,
            BiFunction<TaskRunSnapshot<S>, AgentClient.Answer, Update<S>> completion,
            TerminationPolicy<S> termination) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(claim, "claim");
        Objects.requireNonNull(agent, "agent");
        Objects.requireNonNull(completion, "completion");
        Objects.requireNonNull(termination, "termination");
        var subscribed = new AtomicBoolean();
        return Flux.defer(() -> {
            if (!subscribed.compareAndSet(false, true))
                return Flux.error(new IllegalStateException("task run stream cannot be subscribed more than once"));
            return Flux.usingWhen(Mono.fromSupplier(() -> new ManagedRun<>(claim.get())), run -> {
                var events = new StreamEvents();
                var delivery = Flux.defer(() -> {
                    var execution = Objects.requireNonNull(agent.apply(run.snapshot), "managed execution");
                    run.execution.set(execution);
                    return execution.events()
                        .doOnNext(events::capture)
                        .filter(event -> !(event instanceof AgentStreamEvent.Complete))
                        .concatWith(Flux.defer(() -> {
                            var complete = events.complete;
                            if (complete == null)
                                throw new IllegalStateException("agent stream completed without a Complete event");
                            return execution.toolsDrained().thenMany(Flux.defer(() -> {
                                var update = Objects.requireNonNull(completion.apply(run.snapshot, complete.result()),
                                        "completion decision");
                                requireCompletionStatus(update.status());
                                run.finalizing.set(true);
                                run.stopRenewal.tryEmitEmpty();
                                var finished = persist(key, run.snapshot, update);
                                return Flux.<AgentStreamEvent>just(complete)
                                    .concatWith(interaction(finished, complete.executionId()));
                            }));
                        }));
                });
                var heartbeat = Flux.interval(Duration.ofMillis(leaseLifetime.toMillis() / 3))
                    .concatMap(tick -> Mono
                        .fromCallable(() -> store.renew(key, run.snapshot.lease().token(), leaseLifetime))
                        .subscribeOn(Schedulers.boundedElastic())
                        .onErrorResume(error -> run.finalizing.get() ? Mono.empty() : Mono.error(error)))
                    .takeUntilOther(run.stopRenewal.asMono())
                    .then();
                return Flux.merge(delivery, heartbeat.thenMany(Flux.<AgentStreamEvent>empty()));
            }, run -> Mono.empty(), (run, error) -> terminate(key, run, termination, Termination.failed(error))
                .onErrorResume(cleanupError -> {
                    if (cleanupError != error)
                        error.addSuppressed(cleanupError);
                    return Mono.empty();
                }), run -> terminate(key, run, termination, Termination.cancelled()));
        });
    }

    private Mono<Void> terminate(TaskKey key, ManagedRun<S> run, TerminationPolicy<S> termination, Termination signal) {
        var execution = run.execution.get();
        var drained = execution == null ? Mono.<Void>empty() : execution.toolsDrained();
        return drained
            .then(Mono.fromCallable(() -> lifecycle.load(key)).flatMap(current -> Mono.<Void>fromRunnable(() -> {
                if (current.version() != run.snapshot.version() || current.status() != TaskRunStatus.RUNNING)
                    return;
                var update = termination.decide(run.snapshot, current, signal);
                if (update != null)
                    persist(key, current, update);
            })).subscribeOn(Schedulers.boundedElastic()))
            .doOnError(failure -> log.warn("agent.task.stream.termination.failed errorType={}",
                    failure.getClass().getName()));
    }

    private static void requireCompletionStatus(TaskRunStatus status) {
        if (status != TaskRunStatus.WAITING_FOR_INPUT && status != TaskRunStatus.WAITING_FOR_APPROVAL
                && status != TaskRunStatus.COMPLETED)
            throw new IllegalStateException(
                    "completion status must be WAITING_FOR_INPUT, WAITING_FOR_APPROVAL, or COMPLETED");
    }

    private TaskRunSnapshot<S> persist(TaskKey key, TaskRunSnapshot<S> observed, Update<S> update) {
        Objects.requireNonNull(update, "update");
        TaskRunSnapshot.requirePendingInteraction(update.status(), update.pendingInteraction());
        return store.transition(key, command(observed, update));
    }

    private TaskRunCommand<S> command(TaskRunSnapshot<S> observed, Update<S> update) {
        return new TaskRunCommand<>(observed.version(), update.status(), update.state(), update.pendingInteraction(),
                update.events(), observed.lease() == null ? null : observed.lease().token());
    }

    private static final class ManagedRun<S> {

        private final TaskRunSnapshot<S> snapshot;

        private final AtomicReference<ManagedExecution> execution = new AtomicReference<>();

        private final AtomicBoolean finalizing = new AtomicBoolean();

        private final Sinks.Empty<Void> stopRenewal = Sinks.empty();

        private ManagedRun(TaskRunSnapshot<S> snapshot) {
            this.snapshot = Objects.requireNonNull(snapshot, "claimed snapshot");
        }

    }

    private static final class StreamEvents {

        private String executionId;

        private AgentStreamEvent.Complete complete;

        void capture(AgentStreamEvent event) {
            Objects.requireNonNull(event, "agent stream event");
            if (complete != null)
                throw new IllegalStateException("agent stream emitted an event after Complete");
            if (event instanceof AgentStreamEvent.InteractionRequested)
                throw new IllegalStateException("agent stream cannot publish an interaction before run persistence");
            if (event instanceof AgentStreamEvent.Start start) {
                if (executionId != null)
                    throw new IllegalStateException("agent stream emitted more than one Start event");
                if (start.executionId().isBlank())
                    throw new IllegalStateException("agent stream executionId must not be blank");
                executionId = start.executionId();
                return;
            }
            if (executionId == null)
                throw new IllegalStateException("agent stream emitted an event before Start");
            if (!executionId.equals(event.executionId()))
                throw new IllegalStateException("agent stream executionId changed during the run");
            if (event instanceof AgentStreamEvent.Complete completion)
                complete = completion;
        }

    }

    private static Flux<AgentStreamEvent> interaction(TaskRunSnapshot<?> persisted, String executionId) {
        var pending = persisted.pendingInteraction();
        if (pending == null)
            return Flux.empty();
        var kind = pending.type() == TaskRunInteraction.Type.APPROVAL ? "APPROVAL" : "CLARIFICATION";
        return Flux.just(new AgentStreamEvent.InteractionRequested(executionId, pending.id(), kind, pending.prompt(),
                AgentContentFormat.PLAIN_TEXT));
    }

    public record ManagedExecution(Flux<AgentStreamEvent> events, Mono<Void> toolsDrained) {

        public ManagedExecution {
            Objects.requireNonNull(events, "events");
            Objects.requireNonNull(toolsDrained, "toolsDrained");
        }

        public static ManagedExecution from(AgentStreamExecution execution) {
            Objects.requireNonNull(execution, "execution");
            return new ManagedExecution(execution.events(), execution.toolsDrained());
        }

    }

    public enum TerminationKind {

        ERROR, CANCELLED

    }

    @FunctionalInterface
    public interface TerminationPolicy<S> {

        Update<S> decide(TaskRunSnapshot<S> claimed, TaskRunSnapshot<S> current, Termination termination);

    }

    public record Termination(TerminationKind kind, Throwable error) {

        public Termination {
            Objects.requireNonNull(kind, "kind");
            if ((kind == TerminationKind.ERROR) != (error != null))
                throw new IllegalArgumentException("error termination must carry exactly one failure");
        }

        private static Termination failed(Throwable error) {
            return new Termination(TerminationKind.ERROR, Objects.requireNonNull(error, "error"));
        }

        private static Termination cancelled() {
            return new Termination(TerminationKind.CANCELLED, null);
        }

    }

    /** 业务提供的状态与事件决定；版本由框架从已认领快照绑定。 */
    public record Update<S>(TaskRunStatus status, S state, TaskRunInteraction pendingInteraction,
            List<TaskRunEventData> events) {

        public Update {
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(state, "state");
            events = List.copyOf(Objects.requireNonNull(events, "events"));
            if (events.isEmpty())
                throw new IllegalArgumentException("at least one task event is required");
        }

    }

}
