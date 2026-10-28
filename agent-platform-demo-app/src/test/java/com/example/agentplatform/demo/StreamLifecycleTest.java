package com.example.agentplatform.demo;

import com.example.agentplatform.springai.AgentChatService;
import com.example.agentplatform.springai.AgentRequestExecutor;
import com.example.agentplatform.springai.EvidencePolicy;
import com.example.agentplatform.springai.config.AgentProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class StreamLifecycleTest {

    private final ChatClient client = mock(ChatClient.class);

    private final ChatClient.ChatClientRequestSpec request = mock(ChatClient.ChatClientRequestSpec.class, RETURNS_SELF);

    private final ChatClient.StreamResponseSpec response = mock(ChatClient.StreamResponseSpec.class);

    private AgentChatService service(Flux<String> content, Duration timeout) {
        when(client.prompt()).thenReturn(request);
        when(request.stream()).thenReturn(response);
        when(response.content()).thenReturn(content);
        var properties = new AgentProperties(2000, timeout, Duration.ofMinutes(3), 32000, "测试提示词", Duration.ZERO);
        var executor = new AgentRequestExecutor(ignored -> List.of(), new ObjectMapper(), properties,
                io.micrometer.observation.ObservationRegistry.NOOP);
        return new AgentChatService(client, executor, properties, new EvidencePolicy());
    }

    @Test
    void cancelReachesUpstreamWithoutCompletingOrSubscribingTwice() {
        var cancelled = new AtomicBoolean();
        var agent = service(Flux.<String>never().doOnCancel(() -> cancelled.set(true)), Duration.ofSeconds(30));
        var stream = agent.answerStream("查询客户", java.util.Map.of());
        verifyNoInteractions(client);
        StepVerifier.create(stream)
            .expectNextCount(1)
            .thenAwait(Duration.ofMillis(100))
            .thenCancel()
            .verify(Duration.ofSeconds(5));
        assertThat(cancelled.get()).isTrue();
        verify(client, times(1)).prompt();
    }

    @Test
    void stalledModelTimesOutAndCancelsUpstream() {
        var cancelled = new AtomicBoolean();
        var agent = service(Flux.<String>never().doOnCancel(() -> cancelled.set(true)), Duration.ofMillis(100));
        StepVerifier.create(agent.answerStream("查询客户", java.util.Map.of()))
            .expectNextCount(1)
            .expectErrorSatisfies(error -> assertThat(error)
                .isInstanceOf(com.example.agentplatform.springai.AgentExecutionException.class)
                .hasCauseInstanceOf(java.util.concurrent.TimeoutException.class))
            .verify(Duration.ofSeconds(5));
        assertThat(cancelled.get()).isTrue();
    }

}
