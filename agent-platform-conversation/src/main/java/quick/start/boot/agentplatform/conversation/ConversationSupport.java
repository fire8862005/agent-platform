package quick.start.boot.agentplatform.conversation;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Stream;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import quick.start.boot.agentplatform.conversation.ConversationHistoryStore.Key;
import quick.start.boot.agentplatform.conversation.ConversationHistoryStore.Snapshot;
import quick.start.boot.agentplatform.springai.AgentAnswerHistory;
import quick.start.boot.agentplatform.springai.AgentClient.Answer;
import quick.start.boot.agentplatform.springai.AgentClientFactory;
import quick.start.boot.agentplatform.springai.AgentPreparationContext;
import quick.start.boot.agentplatform.springai.AgentRequest;
import quick.start.boot.agentplatform.springai.AnswerEvidenceStatus;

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

    /** 为 AgentClientFactory.Builder 安装受管文本自动历史，默认仅保存非空且未 BLOCKED 的回答。 */
    public static Consumer<AgentClientFactory.Builder> history(ConversationHistoryStore store, String namespace,
            int recentTurns) {
        return history(store, namespace, recentTurns, ConversationSupport::answerText);
    }

    /** 为 AgentClientFactory.Builder 安装受管文本自动历史，并自定义保存文本投影；自定义投影不能绕过 BLOCKED/空回答保护。 */
    public static Consumer<AgentClientFactory.Builder> history(ConversationHistoryStore store, String namespace,
            int recentTurns, Function<Answer, Optional<String>> projection) {
        Objects.requireNonNull(store, "store");
        validateNamespace(namespace);
        if (recentTurns < 1) {
            throw new IllegalArgumentException("recentTurns must be positive");
        }
        Objects.requireNonNull(projection, "projection");
        var extension = new StoreAnswerHistory(store, namespace, recentTurns, projection);
        return builder -> Objects.requireNonNull(builder, "builder").answerHistory(extension);
    }

    /** 自定义问答接线和持久化投影（用于结构化、原生响应或跨多模型顶层编排）。返回空投影时跳过写入。调用方需在数据库事务外执行。 */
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

    /** 从持久历史生成模型消息。业务可以继续为请求设置 Agent ID、预处理和其它选项。 */
    public static AgentRequest.Builder request(Key key, String question, Snapshot snapshot) {
        return AgentRequest.builder(question)
            .tenantId(key.tenant())
            .subjectId(key.subject())
            .conversationId(key.conversationId())
            .configure(spec -> spec.messages(toMessages(snapshot)));
    }

    private void persist(Key key, UUID turnId, String question, Snapshot snapshot, Optional<String> text) {
        Objects.requireNonNull(text, "history projection")
            .ifPresent(answer -> store.append(key, snapshot.version(), turnId, question, answer));
    }

    private static List<Message> toMessages(Snapshot snapshot) {
        return snapshot.turns()
            .stream()
            .flatMap(turn -> Stream.<Message>of(new UserMessage(turn.question()), new AssistantMessage(turn.answer())))
            .toList();
    }

    private static Optional<String> answerText(Answer result) {
        return Optional.ofNullable(result.answer())
            .filter(text -> result.evidenceStatus() != AnswerEvidenceStatus.BLOCKED && !text.isBlank());
    }

    private static void validateNamespace(String namespace) {
        new Key(namespace, "t", "s", "c");
    }

    private static void validateInput(Key key, UUID turnId, String question) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(turnId, "turnId");
        if (question == null || question.isBlank()) {
            throw new IllegalArgumentException("question must not be blank");
        }
    }

    private static final class StoreAnswerHistory implements AgentAnswerHistory {

        private final ConversationHistoryStore store;

        private final String namespace;

        private final int recentTurns;

        private final Function<Answer, Optional<String>> projection;

        private StoreAnswerHistory(ConversationHistoryStore store, String namespace, int recentTurns,
                Function<Answer, Optional<String>> projection) {
            this.store = store;
            this.namespace = namespace;
            this.recentTurns = recentTurns;
            this.projection = projection;
        }

        @Override
        public void validate(AgentRequest request) {
            Objects.requireNonNull(request, "request");
            keyOf(request);
            if (request.turnId() == null) {
                throw new IllegalArgumentException("turnId is required for automatic conversation history");
            }
        }

        @Override
        public Session open(AgentRequest request, AgentPreparationContext control) {
            control.ensureActive();
            var key = keyOf(request);
            var turnId = Objects.requireNonNull(request.turnId(), "turnId");
            var snapshot = loadRecent(key, control);
            var messages = toMessages(snapshot);
            var originalQuestion = request.message();
            return new Session() {
                @Override
                public List<Message> messages() {
                    return messages;
                }

                @Override
                public void commit(Answer answer, AgentPreparationContext commitControl) {
                    commitControl.ensureActive();
                    Objects.requireNonNull(answer, "answer");
                    if (answer.evidenceStatus() == AnswerEvidenceStatus.BLOCKED || answer.answer() == null
                            || answer.answer().isBlank()) {
                        return;
                    }
                    var projected = Objects.requireNonNull(projection.apply(answer), "history projection")
                        .filter(text -> !text.isBlank());
                    if (projected.isEmpty()) {
                        return;
                    }
                    // 投影可能阻塞或耗时；真正进入持久化写入前必须再次确认未取消且未超时。
                    commitControl.ensureActive();
                    appendTurn(key, snapshot.version(), turnId, originalQuestion, projected.get(), commitControl);
                }
            };
        }

        private Snapshot loadRecent(Key key, AgentPreparationContext control) {
            control.ensureActive();
            if (store instanceof JdbcConversationHistoryStore jdbcStore) {
                return jdbcStore.recent(key, recentTurns, control.remaining());
            }
            return store.recent(key, recentTurns);
        }

        private void appendTurn(Key key, ConversationHistoryStore.Version expected, UUID turnId, String question,
                String answer, AgentPreparationContext commitControl) {
            if (store instanceof JdbcConversationHistoryStore jdbcStore) {
                jdbcStore.append(key, expected, turnId, question, answer, commitControl.remaining());
            }
            else {
                store.append(key, expected, turnId, question, answer);
            }
        }

        private Key keyOf(AgentRequest request) {
            var metadata = request.metadata();
            return new Key(namespace, metadata.tenantId(), metadata.subjectId(), metadata.conversationId());
        }

    }

}
