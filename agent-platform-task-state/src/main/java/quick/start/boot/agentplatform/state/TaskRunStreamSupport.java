package quick.start.boot.agentplatform.state;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Supplier;
import quick.start.boot.agentplatform.springai.AgentClient;
import quick.start.boot.agentplatform.springai.AgentContentFormat;
import quick.start.boot.agentplatform.springai.AgentStreamEvent;
import reactor.core.publisher.Flux;

/**
 * 将持久化任务运行与 Agent 文本流关联。
 *
 * <p>
 * 此类只处理正常完成的路径：订阅时认领任务运行，通过一次比较并更新命令持久化应用的完成决定， 写入成功后才发出完成事件及待处理的交互。错误与取消由应用自行处理。
 * </p>
 */
public final class TaskRunStreamSupport<S> {

    private final TaskRunLifecycle<S> lifecycle;

    public TaskRunStreamSupport(TaskRunStore<S> store) {
        lifecycle = new TaskRunLifecycle<>(Objects.requireNonNull(store, "store"));
    }

    /**
     * 返回只允许订阅一次的发布者。订阅时启动一次任务运行，正常结束时持久化应用的完成决定。 回调只返回数据，两次持久化的比较并更新均由此方法完成。
     */
    public Flux<AgentStreamEvent> stream(TaskKey key, Function<TaskRunSnapshot<S>, Update<S>> start,
            Function<TaskRunSnapshot<S>, Flux<AgentStreamEvent>> agent,
            BiFunction<TaskRunSnapshot<S>, AgentClient.Answer, Update<S>> completion) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(start, "start");
        return run(key, () -> {
            var observed = lifecycle.load(key);
            if (observed.status() == TaskRunStatus.RUNNING)
                throw new IllegalStateException("task run is already running");
            var startUpdate = Objects.requireNonNull(start.apply(observed), "start decision");
            if (startUpdate.status() != TaskRunStatus.RUNNING)
                throw new IllegalStateException("stream start must transition task run to RUNNING");
            return persist(key, observed, startUpdate);
        }, agent, completion);
    }

    /**
     * 仅在成功消费输入后启动流；过期的提交不会调用 Agent。
     */
    public Flux<AgentStreamEvent> resumeInput(TaskKey key, String interactionId,
            Function<TaskRunSnapshot<S>, S> nextState, String eventType, String eventPayload,
            Function<TaskRunSnapshot<S>, Flux<AgentStreamEvent>> agent,
            BiFunction<TaskRunSnapshot<S>, AgentClient.Answer, Update<S>> completion) {
        return run(key, () -> lifecycle.resumeInput(key, interactionId, nextState, eventType, eventPayload), agent,
                completion);
    }

    private Flux<AgentStreamEvent> run(TaskKey key, Supplier<TaskRunSnapshot<S>> claim,
            Function<TaskRunSnapshot<S>, Flux<AgentStreamEvent>> agent,
            BiFunction<TaskRunSnapshot<S>, AgentClient.Answer, Update<S>> completion) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(agent, "agent");
        Objects.requireNonNull(completion, "completion");
        var subscribed = new AtomicBoolean();
        return Flux.defer(() -> {
            if (!subscribed.compareAndSet(false, true))
                throw new IllegalStateException("task run stream cannot be subscribed more than once");
            var started = claim.get();

            var events = new StreamEvents();
            var source = Objects.requireNonNull(agent.apply(started), "agent stream");
            return source.doOnNext(events::capture)
                .filter(event -> !(event instanceof AgentStreamEvent.Complete))
                .concatWith(Flux.defer(() -> {
                    var complete = events.complete;
                    if (complete == null)
                        throw new IllegalStateException("agent stream completed without a Complete event");
                    var decision = Objects.requireNonNull(completion.apply(started, complete.result()),
                            "completion decision");
                    if (decision.status() != TaskRunStatus.WAITING_FOR_INPUT
                            && decision.status() != TaskRunStatus.WAITING_FOR_APPROVAL
                            && decision.status() != TaskRunStatus.COMPLETED)
                        throw new IllegalStateException(
                                "completion status must be WAITING_FOR_INPUT, WAITING_FOR_APPROVAL, or COMPLETED");
                    var finished = persist(key, started, decision);
                    return Flux.<AgentStreamEvent>just(complete)
                        .concatWith(interaction(finished, complete.executionId()));
                }));
        });
    }

    private TaskRunSnapshot<S> persist(TaskKey key, TaskRunSnapshot<S> observed, Update<S> update) {
        Objects.requireNonNull(update, "update");
        TaskRunSnapshot.requirePendingInteraction(update.status(), update.pendingInteraction());
        return lifecycle.transition(key, observed, update.status(), update.state(), update.pendingInteraction(),
                update.eventId(), update.eventType(), update.eventPayload());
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

    /**
     * 由应用提供的待持久化决定；用于并发检查的版本由当前组件提供。
     */
    public record Update<S>(TaskRunStatus status, S state, TaskRunInteraction pendingInteraction, String eventId,
            String eventType, String eventPayload) {

        public Update {
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(state, "state");
            Objects.requireNonNull(eventId, "eventId");
            Objects.requireNonNull(eventType, "eventType");
            Objects.requireNonNull(eventPayload, "eventPayload");
        }
    }

}
