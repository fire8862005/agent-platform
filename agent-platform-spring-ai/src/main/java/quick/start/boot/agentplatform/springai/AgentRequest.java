package quick.start.boot.agentplatform.springai;

import quick.start.boot.agentplatform.core.ExecutionMetadata;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.api.Advisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.content.Media;

/** 一次 Agent 调用的配置；重复订阅时重新创建请求上下文，不保存执行状态。 */
public final class AgentRequest {

    private final ExecutionMetadata metadata;

    private final String message;

    private final Map<String, Object> toolContext;

    private final Supplier<? extends Map<String, Object>> toolContextFactory;

    private final Consumer<ChatClient.ChatClientRequestSpec> configure;

    private final String memoryConversationId;

    private final AgentRequestPreparer preparer;

    private final AgentExecutionPolicy executionPolicy;

    private final AgentExecutionScope executionScope;

    private final AgentContentFormat contentFormat;

    private final List<RequestImage> images;

    private final UUID turnId;

    private final Advisor requiredMemoryAdvisor;

    private AgentRequest(Builder builder) {
        metadata = new ExecutionMetadata(builder.agentId, builder.conversationId, builder.subjectId, builder.tenantId);
        message = builder.message;
        toolContext = snapshot(builder.toolContext);
        toolContextFactory = builder.toolContextFactory;
        configure = builder.configure;
        memoryConversationId = builder.memoryConversationId;
        preparer = builder.preparer;
        executionPolicy = builder.executionPolicy;
        executionScope = builder.executionScope;
        contentFormat = builder.contentFormat;
        images = builder.images;
        turnId = builder.turnId;
        requiredMemoryAdvisor = builder.requiredMemoryAdvisor;
    }

    public static AgentRequest of(String message) {
        return builder(message).build();
    }

    public static Builder builder(String message) {
        return new Builder(message);
    }

    /** 返回附加一张已校验的 PNG/JPEG 图像的新请求；原请求和输入字节不会被修改。 */
    public AgentRequest withImage(byte[] bytes) {
        var builder = copy();
        builder.images = RequestImage.append(images, bytes);
        return builder.build();
    }

    void appendImages(ChatClient.ChatClientRequestSpec prompt) {
        if (!images.isEmpty()) {
            prompt.user(user -> user.media(images.stream().map(RequestImage::toMedia).toArray(Media[]::new)));
        }
    }

    public ExecutionMetadata metadata() {
        return metadata;
    }

    public String message() {
        return message;
    }

    public AgentExecutionPolicy executionPolicy() {
        return executionPolicy;
    }

    public AgentExecutionScope executionScope() {
        return executionScope;
    }

    /** 由业务 Agent 声明前端可采用的展示格式，默认保持安全的纯文本。 */
    public AgentContentFormat contentFormat() {
        return contentFormat;
    }

    AgentRequest inScope(AgentExecutionScope scope) {
        if (executionScope != null && executionScope != scope) {
            throw new IllegalArgumentException("request belongs to another execution scope");
        }
        return copy().executionScope(scope).build();
    }

    public String memoryConversationId() {
        return memoryConversationId;
    }

    /** 本轮持久会话提交标识；仅由请求透传，未安装自动历史时可为空。 */
    public UUID turnId() {
        return turnId;
    }

    Advisor requiredMemoryAdvisor() {
        return requiredMemoryAdvisor;
    }

    public Map<String, Object> toolContext() {
        return toolContext;
    }

    private static Map<String, Object> snapshot(Map<String, Object> values) {
        return Collections.unmodifiableMap(new LinkedHashMap<>(Objects.requireNonNull(values, "toolContext")));
    }

    AgentRequest materializeContext() {
        if (toolContextFactory == null)
            return this;
        var values = new LinkedHashMap<>(toolContext);
        values.putAll(Objects.requireNonNull(toolContextFactory.get(), "toolContextFactory returned null"));
        var builder = copy().toolContext(values);
        builder.toolContextFactory = null;
        return builder.build();
    }

    AgentRequest bind(String agentId) {
        if (metadata.agentId() != null && !metadata.agentId().equals(agentId)) {
            throw new AgentRequestValidationException("请求 Agent ID 与服务定义不一致");
        }
        return copy().agentId(agentId).build();
    }

    AgentRequest routeTo(String agentId) {
        return copy().agentId(Objects.requireNonNull(agentId, "agentId")).build();
    }

    AgentRequest childMetadata(ExecutionMetadata owner) {
        if (requiredMemoryAdvisor != null) {
            throw new IllegalArgumentException("managed memory request cannot be used for child invocation");
        }
        var builder = copy().metadata(
                new ExecutionMetadata(metadata.agentId(), owner.conversationId(), owner.subjectId(), owner.tenantId()));
        // 子调用不默认继承顶层 turnId，避免意外代写父会话轮次。
        builder.turnId = null;
        return builder.build();
    }

    private Builder copy() {
        var builder = builder(message).metadata(metadata).toolContext(toolContext).configure(configure);
        builder.memoryConversationId = memoryConversationId;
        builder.toolContextFactory = toolContextFactory;
        builder.preparer = preparer;
        builder.executionPolicy = executionPolicy;
        builder.executionScope = executionScope;
        builder.contentFormat = contentFormat;
        builder.images = images;
        builder.turnId = turnId;
        builder.requiredMemoryAdvisor = requiredMemoryAdvisor;
        return builder;
    }

    AgentPreparationResult prepare(AgentRequestContext execution) {
        execution.ensureActive();
        var result = preparer == null ? AgentPreparationResult.empty() : Objects.requireNonNull(
                preparer.prepare(new AgentPreparationInput(metadata, message, toolContext), execution.preparation()),
                "preparer returned null");
        execution.ensureActive();
        execution.prepared(result);
        execution.ensureActive();
        return result;
    }

    AgentToolRequest toolRequest() {
        return new AgentToolRequest(message, toolContext);
    }

    void applyConfigure(ChatClient.ChatClientRequestSpec prompt) {
        configure.accept(prompt);
    }

    /** 将本次记忆参数和原生配置应用到请求；执行、工具挂载和治理仍由 Agent 入口管理。 */
    public void configure(ChatClient.ChatClientRequestSpec prompt) {
        configure.accept(prompt);
        if (memoryConversationId != null) {
            prompt.advisors(spec -> spec.param(ChatMemory.CONVERSATION_ID, memoryConversationId));
        }
    }

    public static final class Builder {

        private final String message;

        private String agentId;

        private String conversationId;

        private String subjectId;

        private String tenantId;

        private String memoryConversationId;

        private AgentRequestPreparer preparer;

        private AgentExecutionPolicy executionPolicy = AgentExecutionPolicy.INHERIT;

        private AgentExecutionScope executionScope;

        private AgentContentFormat contentFormat = AgentContentFormat.PLAIN_TEXT;

        private List<RequestImage> images = List.of();

        private UUID turnId;

        private Advisor requiredMemoryAdvisor;

        private Map<String, Object> toolContext = Map.of();

        private Supplier<? extends Map<String, Object>> toolContextFactory;

        private Consumer<ChatClient.ChatClientRequestSpec> configure = prompt -> {
        };

        private Builder(String message) {
            this.message = message;
        }

        public Builder agentId(String value) {
            agentId = value;
            return this;
        }

        /** 仅设置执行会话关联，不启用或修改模型记忆。 */
        public Builder conversationId(String value) {
            org.springframework.util.Assert.hasText(value, "conversationId must not be blank");
            conversationId = value;
            return this;
        }

        /** 独立设置原生记忆会话参数；Client 仍需显式安装记忆 Advisor。 */
        public Builder memoryConversationId(String value) {
            org.springframework.util.Assert.hasText(value, "memoryConversationId must not be blank");
            memoryConversationId = value;
            return this;
        }

        /** 替换执行关联信息，保留独立配置的记忆参数。 */
        public Builder metadata(ExecutionMetadata value) {
            Objects.requireNonNull(value, "metadata");
            agentId = value.agentId();
            conversationId = value.conversationId();
            subjectId = value.subjectId();
            tenantId = value.tenantId();
            return this;
        }

        public Builder subjectId(String value) {
            subjectId = value;
            return this;
        }

        public Builder tenantId(String value) {
            tenantId = value;
            return this;
        }

        public Builder toolContext(Map<String, Object> value) {
            toolContext = snapshot(value);
            return this;
        }

        /** 每次调用或订阅单独求值，并覆盖静态上下文的同名键；适用于请求预算等可变对象。 */
        public Builder toolContextFactory(Supplier<? extends Map<String, Object>> value) {
            toolContextFactory = Objects.requireNonNull(value, "toolContextFactory");
            return this;
        }

        public Builder configure(Consumer<ChatClient.ChatClientRequestSpec> value) {
            configure = Objects.requireNonNull(value, "configure");
            return this;
        }

        public Builder prepare(AgentRequestPreparer value) {
            preparer = Objects.requireNonNull(value, "preparer");
            return this;
        }

        public Builder executionPolicy(AgentExecutionPolicy value) {
            executionPolicy = Objects.requireNonNull(value, "executionPolicy");
            return this;
        }

        public Builder executionScope(AgentExecutionScope value) {
            executionScope = Objects.requireNonNull(value, "executionScope");
            return this;
        }

        public Builder contentFormat(AgentContentFormat value) {
            contentFormat = Objects.requireNonNull(value, "contentFormat");
            return this;
        }

        /** 设置本轮持久会话提交标识；新业务轮次应使用新 UUID。 */
        public Builder turnId(UUID value) {
            turnId = Objects.requireNonNull(value, "turnId");
            return this;
        }

        Builder requiredMemoryAdvisor(Advisor value) {
            requiredMemoryAdvisor = Objects.requireNonNull(value, "requiredMemoryAdvisor");
            return this;
        }

        public AgentRequest build() {
            return new AgentRequest(this);
        }

    }

}
