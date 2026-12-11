package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.core.AgentExecutionEvent;
import quick.start.boot.agentplatform.springai.*;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import tools.jackson.databind.ObjectMapper;
import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import reactor.core.publisher.Flux;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class AgentClientBoundaryTest {

    private final ChatModel model = TestChatModels.create();

    private final List<AgentExecutionEvent> events = new CopyOnWriteArrayList<>();

    private AgentClient client(EvidencePolicy policy) {
        var settings = new AgentProperties(4, 10, "", Duration.ofSeconds(5), Duration.ofSeconds(5),
                Duration.ofSeconds(5));
        var executor = new AgentRequestExecutor(ignored -> List.of(), new ObjectMapper(), settings,
                ObservationRegistry.NOOP, events::add);
        var response = new ChatResponse(List.of(new Generation(new AssistantMessage("answer"))));
        when(model.call(any(Prompt.class))).thenReturn(response);
        when(model.stream(any(Prompt.class))).thenReturn(Flux.just(response));
        return new AgentClientFactory(executor, settings).builder("boundary", ChatClient.builder(model))
            .evidencePolicy(policy)
            .build();
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void exactMaximumMessageLengthIsAcceptedButOneMoreCharacterIsRejected(boolean streaming) {
        var client = client(new EvidencePolicy());
        var request = AgentRequest.of("1234");
        var result = streaming
                ? client.answerStream(request).ofType(AgentStreamEvent.Complete.class).blockLast().result()
                : client.answer(request);
        assertThat(result.answer()).isEqualTo("answer");
        if (streaming) {
            assertThatThrownBy(() -> client.answerStream(AgentRequest.of("12345")))
                .isInstanceOf(AgentRequestValidationException.class);
        }
        else {
            assertThatThrownBy(() -> client.answer(AgentRequest.of("12345")))
                .isInstanceOf(AgentRequestValidationException.class);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void finalPolicyStatusMatchesTheExecutionCompletedEvent(boolean blocked) {
        var client = client(blocked ? new StrictEvidencePolicy() : new EvidencePolicy());
        var result = client.answer(AgentRequest.of("ask"));

        assertThat(result.evidenceStatus())
            .isEqualTo(blocked ? AnswerEvidenceStatus.BLOCKED : AnswerEvidenceStatus.NO_SOURCE);
        assertThat(events).filteredOn(AgentExecutionEvent.Completed.class::isInstance)
            .singleElement()
            .satisfies(event -> assertThat(((AgentExecutionEvent.Completed) event).blocked()).isEqualTo(blocked));
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.NullAndEmptySource
    @ValueSource(strings = { " " })
    void runtimeRejectsMissingIdentifiersBeforeRegistryLookup(String id) {
        var settings = new AgentProperties(100, 100, "", Duration.ofSeconds(5), Duration.ofSeconds(5),
                Duration.ofSeconds(5));
        var registry = mock(AgentRegistry.class);
        var runtime = new AgentRuntime(registry, settings);
        var request = AgentRequest.builder("question").agentId(id).build();
        assertThatThrownBy(() -> runtime.answer(request)).isInstanceOf(AgentRequestValidationException.class);
        assertThatThrownBy(() -> runtime.answerStream(request)).isInstanceOf(AgentRequestValidationException.class);
        assertThatThrownBy(() -> runtime.chatResponse(request)).isInstanceOf(AgentRequestValidationException.class);
        assertThatThrownBy(() -> runtime.chatResponseStream(request))
            .isInstanceOf(AgentRequestValidationException.class);
        verifyNoInteractions(registry);
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.NullAndEmptySource
    @ValueSource(strings = { " " })
    void registryRejectsBlankGroupNames(String name) {
        assertThatIllegalArgumentException().isThrownBy(() -> AgentToolGroupRegistry.builder().group(name, List.of()));
    }

    @Test
    void removingAnAgentReportsWhetherItExisted() {
        var registry = new InMemoryAgentRegistry();
        assertThat(registry.find(null)).isEmpty();
        assertThat(registry.find(" ")).isEmpty();
        assertThat(registry.remove("absent")).isFalse();
        var settings = new AgentProperties(100, 100, "", Duration.ofSeconds(5), Duration.ofSeconds(5),
                Duration.ofSeconds(5));
        var factory = new AgentClientFactory(
                new AgentRequestExecutor(ignored -> List.of(), new ObjectMapper(), settings, ObservationRegistry.NOOP),
                settings);
        registry.register(factory.builder("registered", ChatClient.builder(model)).build());
        assertThat(registry.remove("registered")).isTrue();
        assertThat(registry.find("registered")).isEmpty();
        assertThat(registry.remove("registered")).isFalse();
    }

}
