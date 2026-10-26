package com.example.agentplatform.springai.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("agent")
public record AgentProperties(@DefaultValue("2000") int maxMessageLength,
        @DefaultValue("60s") Duration streamIdleTimeout, @DefaultValue("3m") Duration streamMaxDuration,
        @DefaultValue("32000") int maxOutputLength,
        @DefaultValue("你是企业工具助手。查询业务事实必须使用工具。工具失败时明确说明，不能编造结果或冒充系统来源。") String systemPrompt) {
    public AgentProperties {
        if (maxMessageLength < 1) {
            throw new IllegalArgumentException("agent.max-message-length 必须大于零");
        }
        if (streamIdleTimeout == null || streamIdleTimeout.isZero() || streamIdleTimeout.isNegative()) {
            throw new IllegalArgumentException("agent.stream-idle-timeout 必须大于零");
        }
        if (systemPrompt == null || systemPrompt.isBlank()) {
            throw new IllegalArgumentException("agent.system-prompt 不能为空");
        }
        if (streamMaxDuration == null || streamMaxDuration.isZero() || streamMaxDuration.isNegative()) {
            throw new IllegalArgumentException("agent.stream-max-duration 必须大于零");
        }
        if (maxOutputLength < 1) {
            throw new IllegalArgumentException("agent.max-output-length 必须大于零");
        }
    }
}
