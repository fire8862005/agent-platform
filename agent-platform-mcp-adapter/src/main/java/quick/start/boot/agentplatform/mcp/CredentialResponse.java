package quick.start.boot.agentplatform.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.HashMap;
import java.util.Set;
import org.springframework.util.Assert;

/** 仅在可信凭据边界解析；拒绝 Jackson 将数值等隐式转换为请求头字符串。 */
final class CredentialResponse {

    static BusinessCredentials credentials(JsonNode response, Set<String> allowedHeaders) {
        JsonNode node = response.path("headers");
        Assert.isTrue(node.isObject(), "Business credential headers are required");
        var headers = new HashMap<String, String>();
        node.fields().forEachRemaining(field -> {
            Assert.isTrue(field.getValue().isTextual(), "Business credential headers must be strings");
            headers.put(field.getKey(), field.getValue().asText());
        });
        return new BusinessCredentials(headers, Instant.parse(response.path("expiresAt").asText()), allowedHeaders);
    }

}
