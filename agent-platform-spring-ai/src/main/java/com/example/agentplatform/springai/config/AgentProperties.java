package com.example.agentplatform.springai.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("agent")
public record AgentProperties(@DefaultValue("2000") int maxMessageLength,
        @DefaultValue("60s") Duration streamIdleTimeout, @DefaultValue("3m") Duration streamMaxDuration,
        @DefaultValue("32000") int maxOutputLength, @DefaultValue("") String systemPrompt,
        @DefaultValue("0s") Duration callTimeout) {

    public AgentProperties {
        if (maxMessageLength < 1) {
            throw new IllegalArgumentException("agent.max-message-length 必须大于零");
        }
        if (streamIdleTimeout == null || streamIdleTimeout.isZero() || streamIdleTimeout.isNegative()) {
            throw new IllegalArgumentException("agent.stream-idle-timeout 必须大于零");
        }
        systemPrompt = systemPrompt == null ? "" : systemPrompt;
        if (streamMaxDuration == null || streamMaxDuration.isZero() || streamMaxDuration.isNegative()) {
            throw new IllegalArgumentException("agent.stream-max-duration 必须大于零");
        }
        if (maxOutputLength < 1) {
            throw new IllegalArgumentException("agent.max-output-length 必须大于零");
        }
        if (callTimeout == null || callTimeout.isNegative()) {
            throw new IllegalArgumentException("agent.call-timeout 不能为负数");
        }
    }
}
