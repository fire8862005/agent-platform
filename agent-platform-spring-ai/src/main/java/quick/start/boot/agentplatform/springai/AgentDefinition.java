package quick.start.boot.agentplatform.springai;

import java.util.List;
import java.util.Objects;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.tool.ToolCallbackProvider;

/**
 * 一份可执行 Agent 的运行时定义。
 *
 * <p>
 * 定义只描述运行所需的 Spring AI 组件，不携带数据库实体、用户权限或会话状态。 这些业务信息由应用在创建定义前解析，并通过 resolver、policy 或请求
 * context 传入。
 * </p>
 */
public record AgentDefinition(String id, ChatClient client, AgentToolResolver toolResolver,
        EvidencePolicy evidencePolicy, AgentExecutionPolicy executionPolicy) {

    public AgentDefinition(String id, ChatClient client, AgentToolResolver toolResolver,
            EvidencePolicy evidencePolicy) {
        this(id, client, toolResolver, evidencePolicy, AgentExecutionPolicy.INHERIT);
    }

    public AgentDefinition {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("agent id must not be blank");
        }
        Objects.requireNonNull(client, "client");
        Objects.requireNonNull(toolResolver, "toolResolver");
        Objects.requireNonNull(evidencePolicy, "evidencePolicy");
        Objects.requireNonNull(executionPolicy, "executionPolicy");
    }

    /** 默认无工具，使用通用文本来源策略；业务策略通过 evidencePolicy 显式绑定。 */
    public static Builder builder(String id, ChatClient client) {
        return new Builder(id, client);
    }

    public static final class Builder {

        private final String id;

        private final ChatClient client;

        private AgentToolResolver toolResolver = new DefaultAgentToolResolver(List.of());

        private EvidencePolicy evidencePolicy = new EvidencePolicy();

        private AgentExecutionPolicy executionPolicy = AgentExecutionPolicy.INHERIT;

        private Builder(String id, ChatClient client) {
            if (id == null || id.isBlank()) {
                throw new IllegalArgumentException("agent id must not be blank");
            }
            this.id = id;
            this.client = Objects.requireNonNull(client, "client");
        }

        /** 替换本定义的工具集合，不扫描容器中的其他 provider。 */
        public Builder tools(ToolCallbackProvider... tools) {
            this.toolResolver = new DefaultAgentToolResolver(List.of(tools));
            return this;
        }

        /** 替换静态工具集合，按请求选择允许暴露的工具。 */
        public Builder toolResolver(AgentToolResolver toolResolver) {
            this.toolResolver = Objects.requireNonNull(toolResolver, "toolResolver");
            return this;
        }

        /** 仅用于 answer/answerStream；chatResponse/chatResponseStream 保留原生响应，不应用文本策略。 */
        public Builder evidencePolicy(EvidencePolicy evidencePolicy) {
            this.evidencePolicy = Objects.requireNonNull(evidencePolicy, "evidencePolicy");
            return this;
        }

        public Builder executionPolicy(AgentExecutionPolicy value) {
            executionPolicy = Objects.requireNonNull(value, "executionPolicy");
            return this;
        }

        public AgentDefinition build() {
            return new AgentDefinition(id, client, toolResolver, evidencePolicy, executionPolicy);
        }

    }

}
