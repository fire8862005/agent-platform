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

/** Binds application-provided chat memory to ordinary Agent requests. */
public final class AgentConversations {

    private final String namespace;

    private final MessageChatMemoryAdvisor advisor;

    public AgentConversations(String namespace, ChatMemory memory) {
        this.namespace = component(namespace, "namespace");
        this.advisor = MessageChatMemoryAdvisor.builder(Objects.requireNonNull(memory, "memory")).build();
    }

    /** The application must authorize the key before making the request. */
    public AgentRequest request(Key key, String message) {
        return request(key, message, Map.of());
    }

    /**
     * Adds tool context resolved by the application, never fields copied from the client.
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
            // 192 bits plus a version prefix fit the native JDBC schema's 36-character
            // key.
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
     * A conversation identity resolved by the application, not an authentication
     * credential.
     */
    public record Key(String tenant, String subject, String conversationId) {

        public Key {
            component(tenant, "tenant");
            component(subject, "subject");
            component(conversationId, "ID");
        }

    }

}
