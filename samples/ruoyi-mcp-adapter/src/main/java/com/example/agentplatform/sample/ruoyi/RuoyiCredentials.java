package com.example.agentplatform.sample.ruoyi;

import io.modelcontextprotocol.common.McpTransportContext;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.util.Assert;

/** 来自服务端委托记录的不可变凭据，不进入工具参数或模型消息。 */
public final class RuoyiCredentials {

    static final String CONTEXT_KEY = "ruoyi.credentials";

    private final String authorization;

    private final String clientId;

    public RuoyiCredentials(String authorization, String clientId) {
        Assert.hasText(authorization, "Business authorization is required");
        Assert.hasText(clientId, "Business client ID is required");
        this.authorization = authorization;
        this.clientId = clientId;
    }

    String authorization() {
        return authorization;
    }

    String clientId() {
        return clientId;
    }

    static RuoyiCredentials from(ToolContext context) {
        if (context != null && context.getContext().get("exchange") instanceof McpTransportContext transport
                && transport.get(CONTEXT_KEY) instanceof RuoyiCredentials credentials) {
            return credentials;
        }
        throw new IllegalStateException("Authenticated business delegation is required");
    }

    @Override
    public String toString() {
        return "RuoyiCredentials[REDACTED]";
    }

}
