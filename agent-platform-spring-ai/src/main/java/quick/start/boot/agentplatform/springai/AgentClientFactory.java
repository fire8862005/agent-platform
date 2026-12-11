package quick.start.boot.agentplatform.springai;

import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.DefaultChatClient;
import org.springframework.ai.chat.client.advisor.api.Advisor;
import org.springframework.ai.tool.ToolCallbackProvider;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import quick.start.boot.agentplatform.springai.context.ContextAssemblyAdvisor;
import quick.start.boot.agentplatform.springai.context.ContextBudgetAdvisor;
import quick.start.boot.agentplatform.springai.context.ContextSectionSource;

/** 统一的 AgentClient 创建工厂；构建过程直接形成不可变运行配置并校验受管组合。 */
public final class AgentClientFactory {

    private final AgentRequestExecutor executor;

    private final AgentProperties properties;

    public AgentClientFactory(AgentRequestExecutor executor, AgentProperties properties) {
        this.executor = Objects.requireNonNull(executor, "executor");
        this.properties = Objects.requireNonNull(properties, "properties");
    }

    public Builder builder(String id, ChatClient.Builder nativeBuilder) {
        return new Builder(id, nativeBuilder);
    }

    public final class Builder {

        private final String id;

        private final ChatClient.Builder copy;

        private AgentToolResolver toolResolver = new DefaultAgentToolResolver(List.of());

        private EvidencePolicy evidencePolicy = new EvidencePolicy();

        private AgentExecutionPolicy executionPolicy = AgentExecutionPolicy.INHERIT;

        private ContextBudgetAdvisor contextBudget;

        private List<ContextSectionSource> contextSources = List.of();

        private AgentAnswerHistory answerHistory;

        private Builder(String id, ChatClient.Builder nativeBuilder) {
            if (id == null || id.isBlank()) {
                throw new IllegalArgumentException("agent id must not be blank");
            }
            Objects.requireNonNull(nativeBuilder, "nativeBuilder");
            ChatClient.Builder cloned = Objects.requireNonNull(nativeBuilder.clone(),
                    "ChatClient.Builder.clone() returned null");
            if (cloned == nativeBuilder) {
                throw new IllegalArgumentException("ChatClient.Builder.clone() must return an isolated copy");
            }
            this.id = id;
            this.copy = cloned;
        }

        /** 替换本助手的工具集合，不扫描容器中的其他 provider。 */
        public Builder tools(ToolCallbackProvider... tools) {
            this.toolResolver = new DefaultAgentToolResolver(List.of(tools));
            return this;
        }

        /** 替换静态工具集合，按请求选择允许暴露的工具。 */
        public Builder toolResolver(AgentToolResolver toolResolver) {
            this.toolResolver = Objects.requireNonNull(toolResolver, "toolResolver");
            return this;
        }

        /** 仅用于文本入口；原生响应与结构化入口不应用文本策略。 */
        public Builder evidencePolicy(EvidencePolicy evidencePolicy) {
            this.evidencePolicy = Objects.requireNonNull(evidencePolicy, "evidencePolicy");
            return this;
        }

        public Builder executionPolicy(AgentExecutionPolicy executionPolicy) {
            this.executionPolicy = Objects.requireNonNull(executionPolicy, "executionPolicy");
            return this;
        }

        /** 安装受管工具循环、上下文装配与最终预算检查；同一 Builder 只能声明一次。 */
        public Builder context(ContextBudgetAdvisor budget, ContextSectionSource... sources) {
            if (this.contextBudget != null) {
                throw new IllegalStateException("context already configured");
            }
            this.contextBudget = Objects.requireNonNull(budget, "budget");
            this.contextSources = List.of(Objects.requireNonNull(sources, "sources"));
            return this;
        }

        /** 追加普通业务 Advisor；执行顺序由各 Advisor 的 Ordered 决定。 */
        public Builder advisors(Advisor... advisors) {
            var list = List.of(Objects.requireNonNull(advisors, "advisors"));
            if (!list.isEmpty()) {
                copy.defaultAdvisors(list);
            }
            return this;
        }

        /** 安装受控文本自动历史扩展；同一 Builder 只能声明一次，普通业务通过 ConversationSupport.history 挂载。 */
        public Builder answerHistory(AgentAnswerHistory answerHistory) {
            if (this.answerHistory != null) {
                throw new IllegalStateException("answer history already configured");
            }
            this.answerHistory = Objects.requireNonNull(answerHistory, "answerHistory");
            return this;
        }

        /** 构建期组合函数，用于挂载会话等可选模块能力。 */
        public Builder apply(Consumer<Builder> customizer) {
            Objects.requireNonNull(customizer, "customizer").accept(this);
            return this;
        }

        public AgentClient build() {
            if (contextBudget != null) {
                copy.defaultAdvisors(ContextAssemblyAdvisor.managedPipeline(contextBudget, contextSources));
            }
            ChatClient client = Objects.requireNonNull(copy.build(), "ChatClient.Builder.build() returned null");
            ChatClient.ChatClientRequestSpec probe = Objects.requireNonNull(client.prompt(),
                    "ChatClient.prompt() returned null");
            if (!(probe instanceof DefaultChatClient.DefaultChatClientRequestSpec nativeSpec)) {
                throw new IllegalArgumentException(
                        "unsupported ChatClient implementation: " + client.getClass().getName());
            }
            AdvisorCompositionValidator.validate(nativeSpec.getAdvisors(), contextBudget != null,
                    answerHistory != null);
            var config = new AgentClientConfig(id, client, toolResolver, evidencePolicy, executionPolicy,
                    contextBudget != null, answerHistory);
            return new AgentClient(config, executor, properties);
        }

    }

}
