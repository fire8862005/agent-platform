package com.example.agentplatform.demo.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("agent.web")
public record DemoWebProperties(@DefaultValue("2s") Duration heartbeatInterval) {
    public DemoWebProperties {
        if (heartbeatInterval == null || heartbeatInterval.isZero() || heartbeatInterval.isNegative()) {
            throw new IllegalArgumentException("agent.web.heartbeat-interval 必须大于零");
        }
    }
}
