package com.example.agentplatform.springai;

import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.api.Advisor;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.template.TemplateRenderer;
import org.springframework.util.CollectionUtils;

/** 单次 Agent 请求的配置入口，不暴露工具注册、用户输入或执行入口。 */
public final class AgentPromptSpec {

    private final ChatClient.ChatClientRequestSpec delegate;

    AgentPromptSpec(ChatClient.ChatClientRequestSpec delegate) {
        this.delegate = delegate;
    }

    public AgentPromptSpec system(String text) {
        delegate.system(text);
        return this;
    }

    public AgentPromptSpec system(Consumer<ChatClient.PromptSystemSpec> system) {
        delegate.system(system);
        return this;
    }

    public AgentPromptSpec options(ChatOptions options) {
        ChatOptions snapshot = Objects.requireNonNull(options, "options").copy();
        if (snapshot instanceof ToolCallingChatOptions tools && (!CollectionUtils.isEmpty(tools.getToolCallbacks())
                || !CollectionUtils.isEmpty(tools.getToolNames()) || !CollectionUtils.isEmpty(tools.getToolContext())
                || Boolean.FALSE.equals(tools.getInternalToolExecutionEnabled()))) {
            throw new IllegalArgumentException(
                    "请求级 options 不允许注册工具、设置 ToolContext 或关闭框架工具执行；请通过 resolver 和 context 参数配置");
        }
        delegate.options(snapshot);
        return this;
    }

    public AgentPromptSpec advisors(Advisor... advisors) {
        delegate.advisors(advisors);
        return this;
    }

    public AgentPromptSpec advisors(List<Advisor> advisors) {
        delegate.advisors(advisors);
        return this;
    }

    public AgentPromptSpec advisors(Consumer<ChatClient.AdvisorSpec> advisors) {
        delegate.advisors(advisors);
        return this;
    }

    public AgentPromptSpec templateRenderer(TemplateRenderer renderer) {
        delegate.templateRenderer(renderer);
        return this;
    }

}
