package quick.start.boot.agentplatform.web.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("agent.sse")
public record AgentSseProperties(@DefaultValue("2s") Duration heartbeatInterval) {

    public AgentSseProperties {
        if (heartbeatInterval == null || heartbeatInterval.isNegative()) {
            throw new IllegalArgumentException("agent.sse.heartbeat-interval 不能为负数");
        }
    }

}
