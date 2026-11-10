package quick.start.boot.agentplatform.springai.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("agent")
public record AgentProperties(@DefaultValue("2000") int maxMessageLength, @DefaultValue("32000") int maxOutputLength,
        @DefaultValue("") String systemPrompt, @DefaultValue("3m") Duration executionTimeout,
        @DefaultValue("60s") Duration streamIdleTimeout, @DefaultValue("60s") Duration registryLookupTimeout) {

    public AgentProperties {
        if (maxMessageLength < 1) {
            throw new IllegalArgumentException("agent.max-message-length 必须大于零");
        }
        if (streamIdleTimeout == null || streamIdleTimeout.isZero() || streamIdleTimeout.isNegative()) {
            throw new IllegalArgumentException("agent.stream-idle-timeout 必须大于零");
        }
        systemPrompt = systemPrompt == null ? "" : systemPrompt;
        if (executionTimeout == null || executionTimeout.isZero() || executionTimeout.isNegative()) {
            throw new IllegalArgumentException("agent.execution-timeout 必须大于零");
        }
        if (maxOutputLength < 1) {
            throw new IllegalArgumentException("agent.max-output-length 必须大于零");
        }
        if (registryLookupTimeout == null || registryLookupTimeout.isZero() || registryLookupTimeout.isNegative()) {
            throw new IllegalArgumentException("agent.registry-lookup-timeout 必须大于零");
        }
    }
}
