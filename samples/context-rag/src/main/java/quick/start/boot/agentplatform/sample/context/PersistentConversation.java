package quick.start.boot.agentplatform.sample.context;

import java.util.List;
import java.util.ArrayList;
import java.util.ConcurrentModificationException;
import java.util.Objects;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.memory.ChatMemoryRepository;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 原生 Spring AI {@link ChatClient} 手工版本控制持久会话对照示例：模型调用在事务外，仅成功的完整轮次进入持久化记忆。
 * <p>
 * 本类刻意不依赖 {@code agent-platform-conversation}，保留为底层机制对照；常规业务应优先使用
 * {@code ConversationSupport.scoped(...)}（严格持久历史）或 {@code AgentConversations}（轻量上下文记忆）。
 */
public final class PersistentConversation {

    private static final int RETAINED_MESSAGES = 20;

    private final ChatClient client;

    private final ChatMemoryRepository memory;

    private final Storage storage;

    public PersistentConversation(ChatClient client, ChatMemoryRepository memory, Storage storage) {
        this.client = Objects.requireNonNull(client, "client");
        this.memory = Objects.requireNonNull(memory, "memory");
        this.storage = Objects.requireNonNull(storage, "storage");
    }

    public String answer(ConversationKey key, String question) {
        if (question == null || question.isBlank())
            throw new IllegalArgumentException("question is blank");
        String id = key.storageId();
        var snapshot = load(id);
        var response = client.prompt().messages(snapshot.messages()).user(question).call().chatResponse();
        var generation = Objects.requireNonNull(response, "empty response").getResult();
        if (generation == null || generation.getOutput().hasToolCalls()
                || "length".equalsIgnoreCase(generation.getMetadata().getFinishReason())) {
            throw new IllegalStateException("incomplete conversation response");
        }
        String answer = generation.getOutput().getText();
        if (answer == null || answer.isBlank())
            throw new IllegalStateException("empty conversation response");
        var messages = new ArrayList<>(snapshot.messages());
        messages.add(new UserMessage(question));
        messages.add(new AssistantMessage(answer));
        var retained = List.copyOf(messages.subList(Math.max(0, messages.size() - RETAINED_MESSAGES), messages.size()));
        storage.transactions().executeWithoutResult(status -> {
            int changed = storage.jdbc()
                .update("UPDATE SAMPLE_CONVERSATION SET revision = revision + 1 WHERE id = ? AND revision = ?", id,
                        snapshot.revision());
            if (changed != 1)
                throw new ConcurrentModificationException("conversation changed; reload before retrying");
            memory.saveAll(id, retained);
        });
        return answer;
    }

    public List<Message> history(ConversationKey key) {
        return load(key.storageId()).messages();
    }

    private Snapshot load(String id) {
        try {
            storage.jdbc().update("INSERT INTO SAMPLE_CONVERSATION (id, revision) VALUES (?, 0)", id);
        }
        catch (DuplicateKeyException existing) {
            // 只忽略并发创建同一会话；其他数据库错误向上传递。
        }
        return storage.transactions().execute(status -> {
            Long revision = storage.jdbc()
                .queryForObject("SELECT revision FROM SAMPLE_CONVERSATION WHERE id = ? FOR UPDATE", Long.class, id);
            return new Snapshot(revision, List.copyOf(memory.findByConversationId(id)));
        });
    }

    private record Snapshot(long revision, List<Message> messages) {
    }

    public record Storage(JdbcTemplate jdbc, TransactionTemplate transactions) {
        public Storage {
            Objects.requireNonNull(jdbc, "jdbc");
            Objects.requireNonNull(transactions, "transactions");
        }
    }

}
