package quick.start.boot.agentplatform.conversation;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Stream;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import quick.start.boot.agentplatform.conversation.ConversationHistoryStore.Key;
import quick.start.boot.agentplatform.conversation.ConversationHistoryStore.Snapshot;
import quick.start.boot.agentplatform.springai.AgentClient.Answer;
import quick.start.boot.agentplatform.springai.AgentRequest;
import quick.start.boot.agentplatform.springai.AgentStreamEvent;
import quick.start.boot.agentplatform.springai.AnswerEvidenceStatus;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/** 用持久历史的快照构造短期窗口，并按观测版本提交应用认可的问答。 */
public final class ConversationSupport {

    private final ConversationHistoryStore store;

    private final int recentTurns;

    public ConversationSupport(ConversationHistoryStore store, int recentTurns) {
        this.store = Objects.requireNonNull(store, "store");
        if (recentTurns < 1) {
            throw new IllegalArgumentException("recentTurns must be positive");
        }
        this.recentTurns = recentTurns;
    }

    /** 为文本回答提供默认历史投影，保留非空且未被证据策略阻断的回答。 */
    public Answer answer(Key key, UUID turnId, String question, Function<AgentRequest, Answer> agent) {
        Objects.requireNonNull(agent, "agent");
        return execute(key, turnId, question, snapshot -> agent.apply(request(key, question, snapshot).build()),
                ConversationSupport::answerText);
    }

    /** 自定义问答接线和持久化投影。返回空投影时跳过写入。调用方需在数据库事务外执行。 */
    public <R> R execute(Key key, UUID turnId, String question, Function<Snapshot, R> agent,
            Function<R, Optional<String>> historyProjection) {
        validateInput(key, turnId, question);
        Objects.requireNonNull(agent, "agent");
        Objects.requireNonNull(historyProjection, "historyProjection");
        var snapshot = store.recent(key, recentTurns);
        R result = Objects.requireNonNull(agent.apply(snapshot), "agent result");
        persist(key, turnId, question, snapshot, historyProjection.apply(result));
        return result;
    }

    /** 转发文本增量，等待 Agent 流正常结束并提交轮次后再交付 Complete。 */
    public Flux<AgentStreamEvent> answerStream(Key key, UUID turnId, String question,
            Function<AgentRequest, Flux<AgentStreamEvent>> agent) {
        Objects.requireNonNull(agent, "agent");
        return answerStream(key, turnId, question, builder -> agent.apply(builder.build()),
                ConversationSupport::answerText);
    }

    /** 可为流式请求设置 Agent ID，并自定义需要保存的最终文本。 */
    public Flux<AgentStreamEvent> answerStream(Key key, UUID turnId, String question,
            Function<AgentRequest.Builder, Flux<AgentStreamEvent>> agent,
            Function<Answer, Optional<String>> projection) {
        validateInput(key, turnId, question);
        Objects.requireNonNull(agent, "agent");
        Objects.requireNonNull(projection, "projection");
        return Mono.fromCallable(() -> store.recent(key, recentTurns))
            .subscribeOn(Schedulers.boundedElastic())
            .flatMapMany(snapshot -> completeAfterCommit(agent.apply(request(key, question, snapshot)),
                    complete -> persist(key, turnId, question, snapshot, projection.apply(complete.result()))));
    }

    /** 从持久历史生成模型消息。业务可以继续为请求设置 Agent ID、预处理和其它选项。 */
    public static AgentRequest.Builder request(Key key, String question, Snapshot snapshot) {
        List<Message> messages = snapshot.turns()
            .stream()
            .flatMap(turn -> Stream.<Message>of(new UserMessage(turn.question()), new AssistantMessage(turn.answer())))
            .toList();
        return AgentRequest.builder(question)
            .tenantId(key.tenant())
            .subjectId(key.subject())
            .conversationId(key.conversationId())
            .configure(spec -> spec.messages(messages));
    }

    private void persist(Key key, UUID turnId, String question, Snapshot snapshot, Optional<String> text) {
        Objects.requireNonNull(text, "history projection")
            .ifPresent(answer -> store.append(key, snapshot.version(), turnId, question, answer));
    }

    private static Flux<AgentStreamEvent> completeAfterCommit(Flux<AgentStreamEvent> source,
            Consumer<AgentStreamEvent.Complete> commit) {
        var terminal = new AtomicReference<AgentStreamEvent.Complete>();
        return source.<AgentStreamEvent>handle((event, sink) -> {
            if (terminal.get() != null) {
                sink.error(new IllegalStateException("conversation stream emitted an event after Complete"));
            }
            else if (event instanceof AgentStreamEvent.Complete complete) {
                terminal.set(complete);
            }
            else {
                sink.next(event);
            }
        }).concatWith(Mono.fromCallable(() -> {
            var complete = terminal.get();
            if (complete == null) {
                throw new IllegalStateException("conversation stream ended without a Complete event");
            }
            commit.accept(complete);
            return complete;
        }).subscribeOn(Schedulers.boundedElastic()));
    }

    private static Optional<String> answerText(Answer result) {
        return Optional.ofNullable(result.answer())
            .filter(text -> result.evidenceStatus() != AnswerEvidenceStatus.BLOCKED && !text.isBlank());
    }

    private static void validateInput(Key key, UUID turnId, String question) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(turnId, "turnId");
        if (question == null || question.isBlank()) {
            throw new IllegalArgumentException("question must not be blank");
        }
    }

}
