package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.springai.*;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import tools.jackson.databind.ObjectMapper;
import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.*;
import org.springframework.ai.chat.prompt.Prompt;
import reactor.core.publisher.Flux;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class AgentTimeoutPolicyTest {

    private final ChatModel model = TestChatModels.create();

    private final AgentRequest request = AgentRequest.builder("question").agentId("agent").build();

    private ChatResponse response() {
        return new ChatResponse(List.of(new Generation(new AssistantMessage("answer"))));
    }

    private AgentClient client(AgentProperties properties) {
        return new AgentClientFactory(new AgentRequestExecutor(ignored -> List.of(), new ObjectMapper(), properties,
                ObservationRegistry.NOOP), properties)
            .builder("agent", ChatClient.builder(model))
            .build();
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void registryLookupMayOutlastStreamIdleTimeout(boolean streaming) {
        var properties = new AgentProperties(2000, 32000, "", Duration.ofSeconds(3), Duration.ofMillis(250),
                Duration.ofSeconds(2));
        var client = client(properties);
        var runtime = new AgentRuntime(id -> {
            try {
                new CountDownLatch(1).await(500, TimeUnit.MILLISECONDS);
            }
            catch (InterruptedException error) {
                throw new AssertionError("stream idle timeout must not interrupt registry lookup", error);
            }
            return Optional.of(client);
        }, properties);
        when(model.call(any(Prompt.class))).thenReturn(response());
        when(model.stream(any(Prompt.class))).thenReturn(Flux.just(response()));
        var result = streaming ? runtime.chatResponseStream(request).blockLast(Duration.ofSeconds(5))
                : runtime.chatResponse(request);
        assertThat(result.chatResponse().getResult().getOutput().getText()).isEqualTo("answer");
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void registryTimeoutRejectsLookupBeforeModelExecution(boolean streaming) {
        var properties = new AgentProperties(2000, 32000, "", Duration.ofSeconds(3), Duration.ofSeconds(2),
                Duration.ofMillis(100));
        var client = client(properties);
        var release = new CountDownLatch(1);
        var runtime = new AgentRuntime(id -> {
            try {
                release.await(5, TimeUnit.SECONDS);
            }
            catch (InterruptedException error) {
                Thread.currentThread().interrupt();
            }
            return Optional.of(client);
        }, properties);
        try {
            assertThatThrownBy(() -> {
                if (streaming)
                    runtime.chatResponseStream(request).blockLast(Duration.ofSeconds(5));
                else
                    runtime.chatResponse(request);
            }).hasRootCauseInstanceOf(TimeoutException.class);
            verify(model, never()).call(any(Prompt.class));
            verify(model, never()).stream(any(Prompt.class));
        }
        finally {
            release.countDown();
        }
    }

    @Test
    void synchronousModelIsNotLimitedByStreamIdleTimeout() {
        var properties = new AgentProperties(2000, 32000, "", Duration.ofSeconds(2), Duration.ofMillis(50),
                Duration.ofSeconds(1));
        when(model.call(any(Prompt.class))).thenAnswer(invocation -> {
            new CountDownLatch(1).await(300, TimeUnit.MILLISECONDS);
            return response();
        });
        var client = client(properties);
        var runtime = new AgentRuntime(id -> Optional.of(client), properties);
        assertThat(runtime.chatResponse(request).chatResponse().getResult().getOutput().getText()).isEqualTo("answer");
    }

}
