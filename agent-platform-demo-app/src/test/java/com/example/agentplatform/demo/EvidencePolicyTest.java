package com.example.agentplatform.demo;

import com.example.agentplatform.core.EvidenceTrace;
import com.example.agentplatform.springai.AgentChatService;
import com.example.agentplatform.springai.AnswerEvidenceStatus;
import com.example.agentplatform.springai.EvidencePolicy;
import com.example.agentplatform.springai.config.AgentProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.definition.ToolDefinition;
import reactor.core.publisher.Flux;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class EvidencePolicyTest {

    @Test
    void customPolicyCanRejectSuccessfulEvidenceInSyncAndStreaming() {
        var client = mock(ChatClient.class);
        var request = mock(ChatClient.ChatClientRequestSpec.class, RETURNS_SELF);
        var call = mock(ChatClient.CallResponseSpec.class);
        var stream = mock(ChatClient.StreamResponseSpec.class);
        var tool = mock(ToolCallback.class);
        when(tool.getToolDefinition())
            .thenReturn(ToolDefinition.builder().name("test.query").description("查询").inputSchema("{}").build());
        when(tool.call("{}")).thenReturn("{}");
        var callback = new AtomicReference<ToolCallback>();
        when(client.prompt()).thenReturn(request);
        when(request.toolCallbacks(any(ToolCallback[].class))).thenAnswer(invocation -> {
            callback.set(((ToolCallback[]) invocation.getRawArguments()[0])[0]);
            return request;
        });
        when(request.call()).thenReturn(call);
        when(request.stream()).thenReturn(stream);
        when(call.content()).thenAnswer(invocation -> {
            callback.get().call("{}");
            return "模型摘要";
        });
        when(stream.content()).thenReturn(Flux.defer(() -> {
            callback.get().call("{}");
            return Flux.just("模型摘要");
        }));
        var policy = new EvidencePolicy() {
            @Override
            public AgentChatService.Answer evaluate(String answer, EvidenceTrace trace, String executionId) {
                assertThat(trace.hasSuccessfulEvidence()).isTrue();
                return new AgentChatService.Answer("审核拦截", AnswerEvidenceStatus.BLOCKED, "业务审核", trace.snapshot(),
                        executionId);
            }
        };
        var agent = new AgentChatService(client, List.of(ToolCallbackProvider.from(tool)), new ObjectMapper(),
                new AgentProperties(2000, Duration.ofSeconds(5), Duration.ofMinutes(3), 32000, "测试"), policy,
                ObservationRegistry.NOOP);
        var sync = agent.answer("查询", Map.of());
        var chunks = agent.answerStream("查询", Map.of()).collectList().block(Duration.ofSeconds(5));
        for (var answer : List.of(sync, chunks.getLast().result())) {
            assertThat(answer.answer()).isEqualTo("审核拦截");
            assertThat(answer.evidenceStatus()).isEqualTo(AnswerEvidenceStatus.BLOCKED);
            assertThat(answer.notice()).isEqualTo("业务审核");
            assertThat(answer.tools()).hasSize(1);
            assertThat(answer.executionId()).isNotBlank();
        }
    }

}
