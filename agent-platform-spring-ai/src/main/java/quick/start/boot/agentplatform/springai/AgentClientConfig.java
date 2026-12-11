package quick.start.boot.agentplatform.springai;

import java.util.Objects;
import org.springframework.ai.chat.client.ChatClient;

/** 单个 AgentClient 的不可变运行时配置；不含本次请求的会话、证据或资源状态。 */
record AgentClientConfig(String id, ChatClient client, AgentToolResolver toolResolver, EvidencePolicy evidencePolicy,
        AgentExecutionPolicy executionPolicy, boolean managedContext, AgentAnswerHistory answerHistory) {

    AgentClientConfig {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("agent id must not be blank");
        }
        Objects.requireNonNull(client, "client");
        Objects.requireNonNull(toolResolver, "toolResolver");
        Objects.requireNonNull(evidencePolicy, "evidencePolicy");
        Objects.requireNonNull(executionPolicy, "executionPolicy");
    }

}
