package quick.start.boot.agentplatform.sample.context;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.stream.Stream;
import java.util.stream.Collectors;

/** tenant、subject 必须由已认证的服务端身份提供，不接收模型生成的身份。 */
public record ConversationKey(String tenant, String subject, String conversation) {
    public ConversationKey {
        if (Stream.of(tenant, subject, conversation)
            .anyMatch(value -> value == null || value.isBlank() || value.length() > 64)) {
            throw new IllegalArgumentException("conversation identity must contain 1..64 characters per component");
        }
    }

    public String storageId() {
        return Stream.of(tenant, subject, conversation)
            .map(value -> Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(value.getBytes(StandardCharsets.UTF_8)))
            .collect(Collectors.joining("."));
    }
}
