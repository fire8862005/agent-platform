package com.example.agentplatform.demo;

import com.example.agentplatform.springai.AgentChatService;
import com.example.agentplatform.springai.AgentExecutionException;
import com.example.agentplatform.springai.EvidencePolicy;
import com.example.agentplatform.springai.config.AgentProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.definition.ToolDefinition;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class GenerationLimitsTest {

    private final ChatClient client = mock(ChatClient.class);

    private final ChatClient.ChatClientRequestSpec request = mock(ChatClient.ChatClientRequestSpec.class, RETURNS_SELF);

    private final AtomicBoolean cancelled = new AtomicBoolean();

    private AgentChatService service(Flux<String> content, Duration maxDuration, int maxLength, boolean evidence) {
        var response = mock(ChatClient.StreamResponseSpec.class);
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
        when(request.stream()).thenReturn(response);
        when(response.content()).thenReturn(Flux.defer(() -> {
            if (evidence) {
                callback.get().call("{}");
            }
            return content.doOnCancel(() -> cancelled.set(true));
        }));
        return new AgentChatService(client, List.of(ToolCallbackProvider.from(tool)), new ObjectMapper(),
                new AgentProperties(2000, Duration.ofSeconds(5), maxDuration, maxLength, "测试"), new EvidencePolicy(),
                ObservationRegistry.NOOP);
    }

    @Test
    void continuousTokensCannotExtendTotalDuration() {
        var signals = new java.util.concurrent.atomic.AtomicInteger();
        var agent = service(Flux.interval(Duration.ofMillis(10)).map(index -> {
            signals.incrementAndGet();
            return "x";
        }), Duration.ofMillis(250), 10000, false);
        StepVerifier.create(agent.answerStream("查询", Map.of()))
            .expectNextCount(1)
            .expectErrorSatisfies(error -> assertThat(error).isInstanceOf(AgentExecutionException.class)
                .hasCauseInstanceOf(java.util.concurrent.TimeoutException.class))
            .verify(Duration.ofSeconds(5));
        assertThat(signals.get()).isPositive();
        assertThat(cancelled).isTrue();
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void outputOverflowCancelsBeforeEmittingOrAccumulatingTheOversizedChunk(boolean evidence) {
        var agent = service(Flux.just("ab", "cd", "ef"), Duration.ofSeconds(5), 4, evidence);
        var verification = StepVerifier.create(agent.answerStream("查询", Map.of())).expectNextCount(1);
        if (evidence) {
            verification.assertNext(chunk -> assertThat(chunk.text()).isEqualTo("ab"))
                .assertNext(chunk -> assertThat(chunk.text()).isEqualTo("cd"))
                .assertNext(chunk -> {
                    assertThat(chunk.text()).isNull();
                    assertThat(chunk.result().evidenceStatus().name()).isEqualTo("BLOCKED");
                    assertThat(chunk.result().tools()).hasSize(1);
                    assertThat(chunk.result().answer()).doesNotContain("abcd", "ef");
                })
                .verifyComplete();
        }
        else {
            verification.expectError(AgentExecutionException.class).verify(Duration.ofSeconds(5));
        }
        assertThat(cancelled).isTrue();
    }

    @Test
    void exactOutputLimitCompletesWithEvidence() {
        var agent = service(Flux.just("ab", "cd"), Duration.ofSeconds(5), 4, true);
        var chunks = agent.answerStream("查询", Map.of()).collectList().block(Duration.ofSeconds(5));
        assertThat(chunks.getLast().result().answer()).isEqualTo("abcd");
        assertThat(chunks.getLast().result().evidenceStatus().name()).isEqualTo("TOOL_RESULT_AVAILABLE");
    }

    @Test
    void oversizedSingleChunkIsNotPublished() {
        var agent = service(Flux.just("oversized"), Duration.ofSeconds(5), 4, true);
        var chunks = agent.answerStream("查询", Map.of()).collectList().block(Duration.ofSeconds(5));
        assertThat(chunks).hasSize(2);
        assertThat(chunks).allMatch(chunk -> chunk.text() == null);
        assertThat(chunks.getLast().result().evidenceStatus().name()).isEqualTo("BLOCKED");
    }

    @Test
    void syncOutputIsCheckedAfterTheModelReturns() {
        var agent = service(Flux.empty(), Duration.ofSeconds(5), 4, false);
        var response = mock(ChatClient.CallResponseSpec.class);
        when(request.call()).thenReturn(response);
        when(response.content()).thenReturn("oversized");
        assertThatThrownBy(() -> agent.answer("查询", Map.of())).isInstanceOf(AgentExecutionException.class)
            .hasCauseInstanceOf(IllegalStateException.class);
    }

}
