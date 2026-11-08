package com.example.agentplatform.springai;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.ai.chat.client.advisor.api.Advisor;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.ChatOptions;

/** 准备结果：显式模型配置及可信应用上下文，不携带可执行原生请求函数。 */
public final class AgentPreparationResult {

    private final SystemMessage system;

    private final UserMessage user;

    private final ChatOptions options;

    private final List<Advisor> advisors;

    private final Map<String, Object> toolContext;

    private final String memoryConversationId;

    private AgentPreparationResult(Builder builder) {
        system = PreparationSnapshots.system(builder.system);
        user = PreparationSnapshots.user(builder.user);
        options = PreparationSnapshots.options(builder.options);
        if (options instanceof org.springframework.ai.model.tool.ToolCallingChatOptions toolOptions
                && (!toolOptions.getToolCallbacks().isEmpty() || !toolOptions.getToolNames().isEmpty()
                        || !toolOptions.getToolContext().isEmpty())) {
            throw new IllegalArgumentException(
                    "prepared options cannot attach tools or tool context; use resolver and toolContext");
        }
        if (options != null && options.getClass().getName().equals("org.springframework.ai.openai.OpenAiChatOptions")) {
            OpenAiPreparationOptions.validate(options);
        }
        advisors = List.copyOf(builder.advisors);
        toolContext = Collections.unmodifiableMap(new LinkedHashMap<>(builder.toolContext));
        memoryConversationId = builder.memoryConversationId;
    }

    public static AgentPreparationResult empty() {
        return builder().build();
    }

    public static Builder builder() {
        return new Builder();
    }

    public SystemMessage system() {
        return PreparationSnapshots.system(system);
    }

    public UserMessage user() {
        return PreparationSnapshots.user(user);
    }

    public ChatOptions options() {
        return PreparationSnapshots.options(options);
    }

    public List<Advisor> advisors() {
        return advisors;
    }

    public Map<String, Object> toolContext() {
        return toolContext;
    }

    public String memoryConversationId() {
        return memoryConversationId;
    }

    public static final class Builder {

        private SystemMessage system;

        private UserMessage user;

        private ChatOptions options;

        private List<Advisor> advisors = List.of();

        private Map<String, Object> toolContext = Map.of();

        private String memoryConversationId;

        private Builder() {
        }

        public Builder system(SystemMessage value) {
            system = Objects.requireNonNull(value, "system");
            return this;
        }

        public Builder user(UserMessage value) {
            user = Objects.requireNonNull(value, "user");
            return this;
        }

        public Builder options(ChatOptions value) {
            options = Objects.requireNonNull(value, "options");
            return this;
        }

        public Builder advisors(List<Advisor> value) {
            advisors = List.copyOf(value);
            return this;
        }

        public Builder toolContext(Map<String, Object> value) {
            toolContext = new LinkedHashMap<>(Objects.requireNonNull(value, "toolContext"));
            if (toolContext.containsKey(AgentRequestContext.ADVISOR_CONTEXT_KEY)) {
                throw new IllegalArgumentException("prepared context contains platform reserved key");
            }
            return this;
        }

        public Builder memoryConversationId(String value) {
            org.springframework.util.Assert.hasText(value, "memoryConversationId must not be blank");
            memoryConversationId = value;
            return this;
        }

        public AgentPreparationResult build() {
            return new AgentPreparationResult(this);
        }

    }

}
