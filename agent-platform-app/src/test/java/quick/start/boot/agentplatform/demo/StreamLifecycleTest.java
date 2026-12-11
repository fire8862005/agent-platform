package quick.start.boot.agentplatform.demo;

import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import quick.start.boot.agentplatform.springai.AgentClient;
import quick.start.boot.agentplatform.springai.AgentClientFactory;
import quick.start.boot.agentplatform.springai.AgentExecutionException;
import quick.start.boot.agentplatform.springai.AgentRequest;
import quick.start.boot.agentplatform.springai.AgentRequestExecutor;
import quick.start.boot.agentplatform.springai.EvidencePolicy;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class StreamLifecycleTest {

    private final ChatModel model = TestChatModels.create();

    private AgentClient service(Flux<ChatResponse> responses, Duration timeout) {
        when(model.stream(any(Prompt.class))).thenReturn(responses);
        var properties = new AgentProperties(2000, 32000, "测试提示词", Duration.ofMinutes(3), timeout, timeout);
        var executor = new AgentRequestExecutor(ignored -> List.of(), new ObjectMapper(), properties,
                ObservationRegistry.NOOP);
        return new AgentClientFactory(executor, properties).builder("test", ChatClient.builder(model))
            .toolResolver(ignored -> List.of())
            .evidencePolicy(new EvidencePolicy())
            .build();
    }

    @Test
    void cancelReachesUpstreamWithoutCompletingOrSubscribingTwice() {
        var cancelled = new AtomicBoolean();
        var agent = service(Flux.<ChatResponse>never().doOnCancel(() -> cancelled.set(true)), Duration.ofSeconds(30));
        var stream = agent.answerStream(AgentRequest.builder("查询客户").build());
        verifyNoInteractions(model);
        StepVerifier.create(stream)
            .expectNextCount(1)
            .thenAwait(Duration.ofMillis(100))
            .thenCancel()
            .verify(Duration.ofSeconds(5));
        assertThat(cancelled.get()).isTrue();
        verify(model, times(1)).stream(any(Prompt.class));
    }

    @Test
    void stalledModelTimesOutAndCancelsUpstream() {
        var cancelled = new AtomicBoolean();
        var agent = service(Flux.<ChatResponse>never().doOnCancel(() -> cancelled.set(true)), Duration.ofMillis(100));
        StepVerifier.create(agent.answerStream(AgentRequest.builder("查询客户").build()))
            .expectNextCount(1)
            .expectErrorSatisfies(error -> assertThat(error).isInstanceOf(AgentExecutionException.class)
                .hasCauseInstanceOf(java.util.concurrent.TimeoutException.class))
            .verify(Duration.ofSeconds(5));
        assertThat(cancelled.get()).isTrue();
    }

}
