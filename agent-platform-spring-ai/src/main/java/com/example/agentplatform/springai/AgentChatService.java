package com.example.agentplatform.springai;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.tool.ToolCallback;
import com.example.agentplatform.core.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.time.Duration;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

public final class AgentChatService {

    public static final int MAX_MESSAGE_LENGTH = 2000;

    public static final String DEFAULT_STREAM_IDLE_TIMEOUT = "60s";

    private static final String SYSTEM_PROMPT = "你是企业工具助手。查询业务事实必须使用工具。工具失败时明确说明，不能编造结果或冒充系统来源。";

    private final ChatClient client;

    private final ToolExecutionGateway gateway;

    private final List<RegisteredTool> tools;

    private final ObjectMapper json;

    private final Duration streamIdleTimeout;

    public AgentChatService(ChatClient client, ToolExecutionGateway gateway, List<RegisteredTool> tools,
            ObjectMapper json) {
        this(client, gateway, tools, json,
                org.springframework.boot.convert.DurationStyle.detectAndParse(DEFAULT_STREAM_IDLE_TIMEOUT));
    }

    public AgentChatService(ChatClient client, ToolExecutionGateway gateway, List<RegisteredTool> tools,
            ObjectMapper json, Duration streamIdleTimeout) {
        this.client = client;
        this.gateway = gateway;
        this.tools = List.copyOf(tools);
        this.json = json;
        if (streamIdleTimeout.isZero() || streamIdleTimeout.isNegative()) {
            throw new IllegalArgumentException("流式等待超时必须大于零");
        }
        this.streamIdleTimeout = streamIdleTimeout;
    }

    public Answer answer(String message, ToolInvocationContext context) {
        validateMessage(message);
        var trace = new EvidenceTrace();
        try {
            String answer = prompt(message, context, trace).call().content();
            return finish(answer, trace);
        }
        catch (RuntimeException error) {
            if (trace.snapshot().isEmpty()) {
                throw error;
            }
            return failed(trace);
        }
    }

    public Flux<StreamChunk> answerStream(String message, ToolInvocationContext context) {
        validateMessage(message);
        // defer 确保每次订阅都有独立的轨迹与正文，取消直接向上游传播。
        return Flux.defer(() -> {
            var trace = new EvidenceTrace();
            var answer = new StringBuilder();
            return Flux.defer(() -> prompt(message, context, trace).stream().content())
                .timeout(streamIdleTimeout)
                // 未取得证据的前置正文直接丢弃，不能在最终 complete 时才补做拦截。
                .filter(text -> trace.hasSuccessfulEvidence())
                .map(text -> {
                    answer.append(text);
                    return new StreamChunk(text, null);
                })
                .concatWith(Flux.defer(() -> Flux.just(new StreamChunk(null, finish(answer.toString(), trace)))))
                .onErrorResume(error -> trace.snapshot().isEmpty() ? Flux.error(error)
                        : Flux.just(new StreamChunk(null, failed(trace))));
            // 工具含阻塞 HTTP 调用；Flux 本身不代表阻塞操作已被隔离。
        }).subscribeOn(Schedulers.boundedElastic());
    }

    private ChatClient.ChatClientRequestSpec prompt(String message, ToolInvocationContext context,
            EvidenceTrace trace) {
        ToolCallback[] callbacks = tools.stream()
            .map(tool -> new GatewayToolCallback(tool, gateway, context, trace, json))
            .toArray(ToolCallback[]::new);
        return client.prompt().system(SYSTEM_PROMPT).user(message).toolCallbacks(callbacks);
    }

    private Answer finish(String answer, EvidenceTrace trace) {
        // 有工具调用也不能证明生成文本逐句正确，因此明确标注为待核对摘要。
        if (trace.hasSuccessfulEvidence()) {
            return new Answer(answer, AnswerEvidenceStatus.TOOL_RESULT_AVAILABLE, "有工具结果；模型摘要尚未逐项校验，请核对工具记录。",
                    trace.snapshot());
        }
        return new Answer(new EvidencePolicy().answerOrBlock(answer, trace, true), AnswerEvidenceStatus.BLOCKED,
                "没有成功工具证据，原始模型回答已拦截。", trace.snapshot());
    }

    private Answer failed(EvidenceTrace trace) {
        return new Answer("执行未完成，无法确认业务结论。", AnswerEvidenceStatus.BLOCKED, "请核对工具执行状态；已完成的操作不会因后续失败而撤销。",
                trace.snapshot());
    }

    private void validateMessage(String message) {
        if (message == null || message.isBlank() || message.length() > MAX_MESSAGE_LENGTH) {
            throw new IllegalArgumentException("问题长度必须为 1–" + MAX_MESSAGE_LENGTH + " 字符");
        }
    }

    public record StreamChunk(String text, Answer result) {
    }

    public record Answer(String answer, AnswerEvidenceStatus evidenceStatus, String notice, List<ToolEvidence> tools) {
    }

}
