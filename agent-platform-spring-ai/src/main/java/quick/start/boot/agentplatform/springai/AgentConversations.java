package quick.start.boot.agentplatform.springai;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.Message;
import quick.start.boot.agentplatform.core.ExecutionMetadata;
import quick.start.boot.agentplatform.core.StructuredDigests;

/**
 * 将应用提供的聊天记忆绑定到受管 AgentClient 与普通 Agent 请求。
 */
public final class AgentConversations {

    private final String namespace;

    private final ChatMemory memory;

    private final MessageChatMemoryAdvisor advisor;

    public AgentConversations(String namespace, ChatMemory memory) {
        this.namespace = component(namespace, "namespace");
        this.memory = Objects.requireNonNull(memory, "memory");
        this.advisor = MessageChatMemoryAdvisor.builder(this.memory).build();
    }

    /** 构建期挂载当前对象的唯一轻量记忆 Advisor；多个 Client 可显式共享同一对象。 */
    public Consumer<AgentClientFactory.Builder> memory() {
        return builder -> Objects.requireNonNull(builder, "builder").managedMemory(advisor, namespace);
    }

    /** 创建绑定到当前记忆对象的请求构造器，允许补充 agentId、工具上下文、prepare 或普通 configure。 */
    public AgentRequest.Builder requestBuilder(Key key, String message) {
        Objects.requireNonNull(key, "key");
        return AgentRequest.builder(message)
            .conversationId(key.conversationId())
            .tenantId(key.tenant())
            .subjectId(key.subject())
            .memoryConversationId(storageId(key))
            .requiredMemoryAdvisor(advisor);
    }

    /**
     * 创建普通会话请求；调用方必须先确认当前主体有权访问该会话键。
     */
    public AgentRequest request(Key key, String message) {
        return requestBuilder(key, message).build();
    }

    /**
     * 添加由应用解析的可信工具上下文；不得直接复制客户端提交的字段。
     */
    public AgentRequest request(Key key, String message, Map<String, Object> trustedToolContext) {
        return requestBuilder(key, message)
            .toolContext(Objects.requireNonNull(trustedToolContext, "trustedToolContext"))
            .build();
    }

    /**
     * 读取当前记忆库为该会话保留的消息；调用方必须先确认当前主体有权访问该会话键。
     */
    public List<Message> history(Key key) {
        return List.copyOf(memory.get(storageId(Objects.requireNonNull(key, "key"))));
    }

    /**
     * 清除当前记忆库中该会话的消息；调用方必须先确认当前主体有权访问该会话键。
     */
    public void clear(Key key) {
        memory.clear(storageId(Objects.requireNonNull(key, "key")));
    }

    static String deriveStorageId(String namespace, ExecutionMetadata metadata) {
        Objects.requireNonNull(metadata, "metadata");
        return storageId(namespace, component(metadata.tenantId(), "tenant"),
                component(metadata.subjectId(), "subject"), component(metadata.conversationId(), "ID"));
    }

    private String storageId(Key key) {
        return storageId(namespace, key.tenant(), key.subject(), key.conversationId());
    }

    private static String storageId(String namespace, String tenant, String subject, String conversationId) {
        byte[] digest = StructuredDigests.sha256Bytes(namespace, tenant, subject, conversationId);
        // 192 位摘要加版本前缀不会超过原生 JDBC 表中 36 字符的键长度限制。
        return "ac1_" + Base64.getUrlEncoder().withoutPadding().encodeToString(Arrays.copyOf(digest, 24));
    }

    private static String component(String value, String field) {
        if (value == null || value.isBlank() || value.length() > 512
                || !StandardCharsets.UTF_8.newEncoder().canEncode(value)) {
            throw new AgentRequestValidationException("invalid conversation " + field);
        }
        return value;
    }

    /**
     * 由应用解析的会话标识，不作为认证凭据使用。
     */
    public record Key(String tenant, String subject, String conversationId) {

        public Key {
            component(tenant, "tenant");
            component(subject, "subject");
            component(conversationId, "ID");
        }

    }

}
