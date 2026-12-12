package quick.start.boot.agentplatform.springai;

import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.DefaultChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.client.advisor.api.Advisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.ChatOptions;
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

    public Builder builder(String id, ChatModel model) {
        requireId(id);
        return builder(id, ChatClient.builder(Objects.requireNonNull(model, "model")));
    }

    private static String requireId(String id) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("agent id must not be blank");
        }
        return id;
    }

    public final class Builder {

        private final String id;

        private final ChatClient.Builder copy;

        private AgentToolResolver toolResolver = new DefaultAgentToolResolver(List.of());

        private EvidencePolicy evidencePolicy;

        private AgentExecutionPolicy executionPolicy = AgentExecutionPolicy.INHERIT;

        private ContextBudgetAdvisor contextBudget;

        private List<ContextSectionSource> contextSources = List.of();

        private AgentAnswerHistory answerHistory;

        private Advisor managedMemoryAdvisor;

        private String managedMemoryNamespace;

        private boolean built;

        private Builder(String id, ChatClient.Builder nativeBuilder) {
            this.id = requireId(id);
            Objects.requireNonNull(nativeBuilder, "nativeBuilder");
            ChatClient.Builder cloned = Objects.requireNonNull(nativeBuilder.clone(),
                    "ChatClient.Builder.clone() returned null");
            if (cloned == nativeBuilder) {
                throw new IllegalArgumentException("ChatClient.Builder.clone() must return an isolated copy");
            }
            this.copy = cloned;
        }

        /** 设置默认系统提示词，按声明顺序覆盖隔离副本上的默认系统文本。 */
        public Builder system(String systemPrompt) {
            ensureNotBuilt();
            if (systemPrompt == null || systemPrompt.isBlank()) {
                throw new IllegalArgumentException("systemPrompt must not be blank");
            }
            copy.defaultSystem(systemPrompt);
            return this;
        }

        /** 设置默认模型选项快照；复制传入的可变 Builder，隔离后续外部修改。 */
        public Builder options(ChatOptions.Builder<?> options) {
            ensureNotBuilt();
            Objects.requireNonNull(options, "options");
            ChatOptions.Builder<?> cloned = Objects.requireNonNull(options.clone(),
                    "ChatOptions.Builder.clone() returned null");
            if (cloned == options) {
                throw new IllegalArgumentException("ChatOptions.Builder.clone() must return an isolated copy");
            }
            copy.defaultOptions(cloned);
            return this;
        }

        /** 在隔离的原生 ChatClient.Builder 副本上执行高级原生定制，仅限构建期同步使用。 */
        public Builder nativeBuilder(Consumer<ChatClient.Builder> customizer) {
            ensureNotBuilt();
            Objects.requireNonNull(customizer, "customizer").accept(copy);
            return this;
        }

        /** 替换本助手的工具集合，不扫描容器中的其他 provider。 */
        public Builder tools(ToolCallbackProvider... tools) {
            ensureNotBuilt();
            this.toolResolver = new DefaultAgentToolResolver(List.of(tools));
            return this;
        }

        /** 替换静态工具集合，按请求选择允许暴露的工具。 */
        public Builder toolResolver(AgentToolResolver toolResolver) {
            ensureNotBuilt();
            this.toolResolver = Objects.requireNonNull(toolResolver, "toolResolver");
            return this;
        }

        /** 仅用于文本入口；同一 Builder 只能声明一次，防止组合与手写策略互相覆盖。 */
        public Builder evidencePolicy(EvidencePolicy evidencePolicy) {
            ensureNotBuilt();
            if (this.evidencePolicy != null) {
                throw new IllegalStateException("evidence policy already configured");
            }
            this.evidencePolicy = Objects.requireNonNull(evidencePolicy, "evidencePolicy");
            return this;
        }

        public Builder executionPolicy(AgentExecutionPolicy executionPolicy) {
            ensureNotBuilt();
            this.executionPolicy = Objects.requireNonNull(executionPolicy, "executionPolicy");
            return this;
        }

        /** 安装受管工具循环、上下文装配与最终预算检查；同一 Builder 只能声明一次。 */
        public Builder context(ContextBudgetAdvisor budget, ContextSectionSource... sources) {
            ensureNotBuilt();
            if (this.contextBudget != null) {
                throw new IllegalStateException("context already configured");
            }
            this.contextBudget = Objects.requireNonNull(budget, "budget");
            this.contextSources = List.of(Objects.requireNonNull(sources, "sources"));
            return this;
        }

        /** 追加普通业务 Advisor；执行顺序由各 Advisor 的 Ordered 决定。 */
        public Builder advisors(Advisor... advisors) {
            ensureNotBuilt();
            var list = List.of(Objects.requireNonNull(advisors, "advisors"));
            if (!list.isEmpty()) {
                copy.defaultAdvisors(list);
            }
            return this;
        }

        /** 安装受控文本自动历史扩展；同一 Builder 只能声明一次。 */
        public Builder answerHistory(AgentAnswerHistory answerHistory) {
            ensureNotBuilt();
            if (this.answerHistory != null) {
                throw new IllegalStateException("answer history already configured");
            }
            this.answerHistory = Objects.requireNonNull(answerHistory, "answerHistory");
            return this;
        }

        Builder managedMemory(MessageChatMemoryAdvisor advisor, String namespace) {
            ensureNotBuilt();
            if (this.managedMemoryAdvisor != null) {
                throw new IllegalStateException("managed memory already configured");
            }
            this.managedMemoryAdvisor = Objects.requireNonNull(advisor, "advisor");
            this.managedMemoryNamespace = Objects.requireNonNull(namespace, "namespace");
            copy.defaultAdvisors(advisor);
            return this;
        }

        /** 构建期组合函数，用于挂载 RAG、会话等可选模块能力。 */
        public Builder apply(Consumer<Builder> customizer) {
            ensureNotBuilt();
            Objects.requireNonNull(customizer, "customizer").accept(this);
            return this;
        }

        public AgentClient build() {
            ensureNotBuilt();
            built = true;
            AgentClientConfig.ManagedContextAdvisors managedContext = null;
            if (contextBudget != null) {
                List<Advisor> pipeline = ContextAssemblyAdvisor.managedPipeline(contextBudget, contextSources);
                managedContext = AgentClientConfig.ManagedContextAdvisors.fromPipeline(pipeline);
                copy.defaultAdvisors(pipeline);
            }
            ChatClient client = Objects.requireNonNull(copy.build(), "ChatClient.Builder.build() returned null");
            ChatClient.ChatClientRequestSpec probe = Objects.requireNonNull(client.prompt(),
                    "ChatClient.prompt() returned null");
            if (!(probe instanceof DefaultChatClient.DefaultChatClientRequestSpec nativeSpec)) {
                throw new IllegalArgumentException(
                        "unsupported ChatClient implementation: " + client.getClass().getName());
            }
            var validated = AdvisorCompositionValidator.validateBuild(nativeSpec.getAdvisors(), managedContext,
                    answerHistory != null, managedMemoryAdvisor);
            if ((managedMemoryAdvisor != null || answerHistory != null)
                    && nativeSpec.getAdvisorParams().containsKey(ChatMemory.CONVERSATION_ID)) {
                throw new IllegalArgumentException(
                        "preset ChatMemory.CONVERSATION_ID is not allowed with managed conversations or automatic history");
            }
            var resolvedPolicy = evidencePolicy != null ? evidencePolicy : new EvidencePolicy();
            var config = new AgentClientConfig(id, client, toolResolver, resolvedPolicy, executionPolicy,
                    managedContext, validated.standaloneBudget(), answerHistory, validated.citedRag(),
                    managedMemoryAdvisor, managedMemoryNamespace);
            return new AgentClient(config, executor, properties);
        }

        private void ensureNotBuilt() {
            if (built) {
                throw new IllegalStateException("builder already built");
            }
        }

    }

}
