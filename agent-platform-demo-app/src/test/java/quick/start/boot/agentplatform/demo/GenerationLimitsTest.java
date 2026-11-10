package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.springai.AgentClientFactory;
import quick.start.boot.agentplatform.springai.AgentDefinition;
import quick.start.boot.agentplatform.springai.AgentRequest;
import quick.start.boot.agentplatform.springai.AgentClient;
import quick.start.boot.agentplatform.springai.AgentStreamEvent;
import quick.start.boot.agentplatform.springai.AgentRequestExecutor;
import quick.start.boot.agentplatform.springai.AgentExecutionException;
import quick.start.boot.agentplatform.springai.StrictEvidencePolicy;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class GenerationLimitsTest {

    private final org.springframework.ai.chat.model.ChatModel model = mock(
            org.springframework.ai.chat.model.ChatModel.class);

    private final ChatClient client = ChatClient.builder(model).build();

    private org.springframework.ai.chat.model.ChatResponse response(String text) {
        return new org.springframework.ai.chat.model.ChatResponse(
                List.of(new org.springframework.ai.chat.model.Generation(
                        new org.springframework.ai.chat.messages.AssistantMessage(text))));
    }

    private final AtomicBoolean cancelled = new AtomicBoolean();

    private AgentClient service(Flux<String> content, Duration maxDuration, int maxLength, boolean evidence) {
        var tool = mock(ToolCallback.class);
        when(tool.getToolDefinition())
            .thenReturn(ToolDefinition.builder().name("test.query").description("查询").inputSchema("{}").build());
        when(tool.call("{}")).thenReturn("{}");
        when(model.stream(any(org.springframework.ai.chat.prompt.Prompt.class))).thenAnswer(invocation -> {
            org.springframework.ai.chat.prompt.Prompt prompt = invocation.getArgument(0);
            return Flux.defer(() -> {
                if (evidence) {
                    ((org.springframework.ai.model.tool.ToolCallingChatOptions) prompt.getOptions()).getToolCallbacks()
                        .getFirst()
                        .call("{}");
                }
                return content.map(this::response).doOnCancel(() -> cancelled.set(true));
            });
        });
        var properties = new AgentProperties(2000, maxLength, "测试", maxDuration, Duration.ofSeconds(5),
                Duration.ofSeconds(5));
        var executor = new AgentRequestExecutor(ignored -> List.of(tool), new ObjectMapper(), properties,
                ObservationRegistry.NOOP);
        return new AgentClientFactory(executor, properties).create(AgentDefinition.builder("test", client)
            .toolResolver(ignored -> List.of(tool))
            .evidencePolicy(new StrictEvidencePolicy())
            .build());
    }

    @Test
    void continuousTokensCannotExtendTotalDuration() {
        var signals = new java.util.concurrent.atomic.AtomicInteger();
        var agent = service(Flux.interval(Duration.ofMillis(10)).map(index -> {
            signals.incrementAndGet();
            return "x";
        }), Duration.ofMillis(250), 10000, false);
        StepVerifier.create(agent.answerStream(AgentRequest.builder("查询").build()))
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
        var verification = StepVerifier.create(agent.answerStream(AgentRequest.builder("查询").build()))
            .expectNextCount(1);
        if (evidence) {
            verification
                .assertNext(event -> assertThat(event).isInstanceOfSatisfying(AgentStreamEvent.Delta.class,
                        delta -> assertThat(delta.text()).isEqualTo("ab")))
                .assertNext(event -> assertThat(event).isInstanceOfSatisfying(AgentStreamEvent.Delta.class,
                        delta -> assertThat(delta.text()).isEqualTo("cd")));
        }
        verification.expectErrorSatisfies(error -> {
            assertThat(error).isInstanceOf(AgentExecutionException.class);
            assertThat(((AgentExecutionException) error).evidence()).hasSize(evidence ? 1 : 0);
        }).verify(Duration.ofSeconds(5));
        assertThat(cancelled).isTrue();
    }

    @Test
    void exactOutputLimitCompletesWithEvidence() {
        var agent = service(Flux.just("ab", "cd"), Duration.ofSeconds(5), 4, true);
        var chunks = agent.answerStream(AgentRequest.builder("查询").build()).collectList().block(Duration.ofSeconds(5));
        assertThat(chunks.getLast()).isInstanceOfSatisfying(AgentStreamEvent.Complete.class, complete -> {
            assertThat(complete.result().answer()).isEqualTo("abcd");
            assertThat(complete.result().evidenceStatus().name()).isEqualTo("TOOL_RESULT_AVAILABLE");
        });
    }

    @Test
    void oversizedSingleChunkIsNotPublished() {
        var agent = service(Flux.just("oversized"), Duration.ofSeconds(5), 4, true);
        StepVerifier.create(agent.answerStream(AgentRequest.builder("查询").build()))
            .expectNextCount(1)
            .expectErrorSatisfies(error -> {
                assertThat(error).isInstanceOf(AgentExecutionException.class);
                assertThat(((AgentExecutionException) error).evidence()).hasSize(1);
            })
            .verify(Duration.ofSeconds(5));
    }

    @Test
    void syncOutputIsCheckedAfterTheModelReturns() {
        var agent = service(Flux.empty(), Duration.ofSeconds(5), 4, false);
        when(model.call(any(org.springframework.ai.chat.prompt.Prompt.class))).thenReturn(response("oversized"));
        assertThatThrownBy(() -> agent.answer(AgentRequest.builder("查询").build()))
            .isInstanceOf(AgentExecutionException.class)
            .hasCauseInstanceOf(IllegalStateException.class);
    }

}
