package quick.start.boot.agentplatform.springai;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;
import java.util.Objects;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;

/**
 * 将应用提供的聊天记忆绑定到普通 Agent 请求。
 */
public final class AgentConversations {

    private final String namespace;

    private final MessageChatMemoryAdvisor advisor;

    public AgentConversations(String namespace, ChatMemory memory) {
        this.namespace = component(namespace, "namespace");
        this.advisor = MessageChatMemoryAdvisor.builder(Objects.requireNonNull(memory, "memory")).build();
    }

    /**
     * 创建普通会话请求；调用方必须先确认当前主体有权访问该会话键。
     */
    public AgentRequest request(Key key, String message) {
        return request(key, message, Map.of());
    }

    /**
     * 添加由应用解析的可信工具上下文；不得直接复制客户端提交的字段。
     */
    public AgentRequest request(Key key, String message, Map<String, Object> trustedToolContext) {
        Objects.requireNonNull(key, "key");
        return AgentRequest.builder(message)
            .conversationId(key.conversationId())
            .tenantId(key.tenant())
            .subjectId(key.subject())
            .memoryConversationId(storageId(key))
            .toolContext(Objects.requireNonNull(trustedToolContext, "trustedToolContext"))
            .configure(spec -> spec.advisors(advisor))
            .build();
    }

    private String storageId(Key key) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            for (String value : new String[] { namespace, key.tenant(), key.subject(), key.conversationId() }) {
                byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
                digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
                digest.update(bytes);
            }
            // 192 位摘要加版本前缀不会超过原生 JDBC 表中 36 字符的键长度限制。
            return "ac1_" + Base64.getUrlEncoder().withoutPadding().encodeToString(Arrays.copyOf(digest.digest(), 24));
        }
        catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 is unavailable", error);
        }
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
