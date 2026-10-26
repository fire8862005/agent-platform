package com.example.agentplatform.springai;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.tool.ToolCallback;
import com.example.agentplatform.core.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;

public final class AgentChatService {

    private final ChatClient client;

    private final ToolExecutionGateway gateway;

    private final List<RegisteredTool> tools;

    private final ObjectMapper json;

    public AgentChatService(ChatClient client, ToolExecutionGateway gateway, List<RegisteredTool> tools,
            ObjectMapper json) {
        this.client = client;
        this.gateway = gateway;
        this.tools = List.copyOf(tools);
        this.json = json;
    }

    public Answer answer(String message, ToolInvocationContext context) {
        if (message == null || message.isBlank() || message.length() > 2000) {
            throw new IllegalArgumentException("问题长度必须为 1–2000 字符");
        }
        var trace = new EvidenceTrace();
        ToolCallback[] callbacks = tools.stream()
            .map(tool -> new GatewayToolCallback(tool, gateway, context, trace, json))
            .toArray(ToolCallback[]::new);
        try {
            String answer = client.prompt()
                .system("你是企业工具助手。查询业务事实必须使用工具。工具失败时明确说明，不能编造结果或冒充系统来源。")
                .user(message)
                .toolCallbacks(callbacks)
                .call()
                .content();
            // 有工具调用也不能证明生成文本逐句正确，因此明确标注为待核对摘要。
            if (trace.hasSuccessfulEvidence()) {
                return new Answer(answer, "TOOL_RESULT_AVAILABLE", "有工具结果；模型摘要尚未逐项校验，请核对工具记录。", trace.snapshot());
            }
            return new Answer(new EvidencePolicy().answerOrBlock(answer, trace, true), "BLOCKED", "没有成功工具证据，原始模型回答已拦截。",
                    trace.snapshot());
        }
        catch (RuntimeException error) {
            if (trace.snapshot().isEmpty()) {
                throw error;
            }
            return new Answer("执行未完成，无法确认业务结论。", "BLOCKED", "请核对工具执行状态；已完成的操作不会因后续失败而撤销。", trace.snapshot());
        }
    }

    public record Answer(String answer, String evidenceStatus, String notice, List<ToolEvidence> tools) {
    }

}
