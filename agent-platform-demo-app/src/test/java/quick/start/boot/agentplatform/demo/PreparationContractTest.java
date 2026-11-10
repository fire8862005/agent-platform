package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.springai.*;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.*;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.*;
import org.springframework.ai.chat.model.*;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;
import reactor.core.publisher.Flux;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class PreparationContractTest {

    private final ChatModel model = mock(ChatModel.class);

    private final List<String> order = new CopyOnWriteArrayList<>();

    private final ChatResponse response = new ChatResponse(List.of(new Generation(new AssistantMessage("answer"))));

    private final AgentProperties properties = new AgentProperties(2000, 32000, "", Duration.ofSeconds(5),
            Duration.ofSeconds(5), Duration.ofSeconds(5));

    private final AgentRequestExecutor executor = new AgentRequestExecutor(ignored -> List.of(), new ObjectMapper(),
            properties, ObservationRegistry.NOOP);

    private final AgentClientFactory factory = new AgentClientFactory(executor, properties);

    private AgentDefinition definition(ChatClient client) {
        return new AgentDefinition("agent", client, request -> {
            order.add("resolve");
            assertThat(request.message()).isEqualTo("question");
            assertThat(request.context()).containsEntry("a", 2).containsEntry("b", 3);
            return List.of();
        }, new EvidencePolicy());
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2, 3, 4, 5, 6, 7})
    void allEightEntrypointsUseTheSamePreparationSequence(int entry) {
        when(model.call(any(Prompt.class))).thenAnswer(invocation -> {
            order.add("model");
            assertPrompt(invocation.getArgument(0));
            return response;
        });
        when(model.stream(any(Prompt.class))).thenAnswer(invocation -> {
            order.add("model");
            assertPrompt(invocation.getArgument(0));
            return Flux.just(response);
        });
        var definition = definition(ChatClient.builder(model).build());
        var client = factory.create(definition);
        var registry = new InMemoryAgentRegistry();
        registry.register(definition);
        var runtime = new AgentRuntime(registry, factory);
        var factories = new AtomicInteger();
        var request = AgentRequest.builder("question").agentId("agent").memoryConversationId("request-memory")
            .toolContext(Map.of("a", 1, "b", 1)).toolContextFactory(() -> {
                factories.incrementAndGet();
                return Map.of("a", 2);
            }).prepare((input, context) -> {
                order.add("prepare");
                assertThat(input.metadata().agentId()).isEqualTo("agent");
                assertThat(input.context()).containsEntry("a", 2);
                context.ensureActive();
                return AgentPreparationResult.builder().system(new SystemMessage("prepared system"))
                    .user(new UserMessage("enhanced question")).toolContext(Map.of("b", 3))
                    .memoryConversationId("prepared-memory").build();
            }).configure(prompt -> {
                order.add("configure");
                prompt.system("base system").user("base question");
                prompt.advisors(spec -> spec.param(ChatMemory.CONVERSATION_ID, "wrong-memory"));
            }).build();
        switch (entry) {
            case 0 -> client.answer(request, () -> lifecycle());
            case 1 -> client.answerStream(request, () -> lifecycle()).blockLast();
            case 2 -> client.chatResponse(request, () -> lifecycle());
            case 3 -> client.chatResponseStream(request, () -> lifecycle()).blockLast();
            case 4 -> runtime.answer(request, () -> lifecycle());
            case 5 -> runtime.answerStream(request, () -> lifecycle()).blockLast();
            case 6 -> runtime.chatResponse(request, () -> lifecycle());
            case 7 -> runtime.chatResponseStream(request, () -> lifecycle()).blockLast();
            default -> throw new AssertionError();
        }
        assertThat(order).containsExactly("start", "prepare", "prepared", "configure", "resolve", "model", "complete", "close");
        assertThat(factories).hasValue(1);
    }

    private <T> AgentExecutionLifecycle<T> lifecycle() {
        return new AgentExecutionLifecycle<>() {
            public void onStart(AgentRequestContext context) {
                order.add("start");
            }

            public void onPrepared(AgentPreparationResult result, AgentPreparationContext context) {
                order.add("prepared");
                assertThat(result.user().getText()).isEqualTo("enhanced question");
            }

            public void onComplete() {
                order.add("complete");
            }

            public void close() {
                order.add("close");
            }
        };
    }

    private void assertPrompt(Prompt prompt) {
        assertThat(prompt.getInstructions().stream().filter(UserMessage.class::isInstance).toList())
            .extracting(Message::getText)
            .containsExactly("enhanced question");
        assertThat(prompt.getSystemMessage().getText()).isEqualTo("prepared system");
    }

    @Test
    void replacementPreservesHistoryClearsSlotParametersAndDeduplicatesAdvisorInstances() {
        var visits = new AtomicInteger();
        var memory = new java.util.concurrent.atomic.AtomicReference<>();
        CallAdvisor advisor = new CallAdvisor() {
            public String getName() {
                return "capture";
            }

            public int getOrder() {
                return 0;
            }

            public ChatClientResponse adviseCall(org.springframework.ai.chat.client.ChatClientRequest request,
                    CallAdvisorChain chain) {
                visits.incrementAndGet();
                memory.set(request.context().get(ChatMemory.CONVERSATION_ID));
                return chain.nextCall(request);
            }
        };
        var captured = new java.util.concurrent.atomic.AtomicReference<Prompt>();
        when(model.call(any(Prompt.class))).thenAnswer(invocation -> {
            captured.set(invocation.getArgument(0));
            return response;
        });
        var definition = new AgentDefinition("agent", ChatClient.builder(model).defaultAdvisors(advisor).build(),
                ignored -> List.of(), new EvidencePolicy());
        var media = new byte[] { 1, 2, 3 };
        var message = UserMessage.builder()
            .text("prepared {literal}")
            .metadata(Map.of("nested", new ArrayList<>(List.of("original"))))
            .media(List.of(org.springframework.ai.content.Media.builder()
                .mimeType(org.springframework.util.MimeTypeUtils.IMAGE_PNG)
                .data(media)
                .build()))
            .build();
        var options = OpenAiChatOptions.builder()
            .temperature(0.2)
            .extraBody(new LinkedHashMap<>(Map.of("nested", new ArrayList<>(List.of("original")))))
            .build();
        var result = AgentPreparationResult.builder()
            .user(message)
            .options(options)
            .advisors(List.of(advisor))
            .memoryConversationId("prepared-memory")
            .build();
        options.getExtraBody().put("nested", List.of("changed"));
        message.getMetadata().put("nested", List.of("changed"));
        result.user().getMetadata().put("nested", List.of("external change"));
        media[0] = 9;
        factory.create(definition)
            .chatResponse(AgentRequest.builder("question")
                .configure(prompt -> prompt.messages(new UserMessage("history"), new AssistantMessage("past answer"))
                    .user(spec -> spec.text("base {literal}")
                        .param("literal", "rendered")
                        .metadata(Map.of("old", "metadata"))))
                .prepare((input, context) -> result)
                .build());
        assertThat(visits).hasValue(1);
        assertThat(memory.get()).isEqualTo("prepared-memory");
        assertThat(captured.get().getInstructions()).extracting(Message::getText)
            .containsExactly("history", "past answer", "prepared {literal}");
        var user = captured.get().getUserMessage();
        assertThat(user.getMetadata()).doesNotContainKey("old");
        assertThat(user.getMetadata()).containsEntry("nested", List.of("original"));
        assertThat((byte[]) user.getMedia().getFirst().getData()).containsExactly(1, 2, 3);
        assertThat(((OpenAiChatOptions) captured.get().getOptions()).getExtraBody()).containsEntry("nested",
                List.of("original"));
    }

    @Test
    void missingPreparerStillNotifiesPreparedAndNullResultsFailBeforeConfiguration() {
        var prepared = new AtomicInteger();
        when(model.call(any(Prompt.class))).thenReturn(response);
        var client = factory.create(new AgentDefinition("agent", ChatClient.builder(model).build(),
                ignored -> List.of(), new EvidencePolicy()));
        client.chatResponse(AgentRequest.of("question"), () -> new AgentExecutionLifecycle<>() {
            public void onPrepared(AgentPreparationResult result, AgentPreparationContext context) {
                prepared.incrementAndGet();
                assertThat(result.toolContext()).isEmpty();
            }
        });
        assertThat(prepared).hasValue(1);
        clearInvocations(model);
        assertThatThrownBy(() -> client.chatResponse(AgentRequest.builder("question")
            .prepare((input, context) -> null)
            .configure(prompt -> fail("must not configure"))
            .build())).hasStackTraceContaining("preparer returned null");
        verify(model, never()).call(any(Prompt.class));
        assertThatThrownBy(() -> AgentPreparationResult.builder()
            .toolContext(Map.of(AgentRequestContext.ADVISOR_CONTEXT_KEY, "bad")))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void unsupportedOptionsAndToolsInPreparationFailClosed() {
        assertThatThrownBy(() -> AgentPreparationResult.builder()
            .options(mock(org.springframework.ai.chat.prompt.ChatOptions.class))
            .build()).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("unsupported prepared options");
        var toolOptions = OpenAiChatOptions.builder().toolNames("forbidden").build();
        assertThatThrownBy(() -> AgentPreparationResult.builder().options(toolOptions).build())
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("cannot attach tools");
        var rawTool = new org.springframework.ai.openai.api.OpenAiApi.FunctionTool(
                new org.springframework.ai.openai.api.OpenAiApi.FunctionTool.Function("raw", "raw", Map.of(), false));
        var nativeOptions = OpenAiChatOptions.builder().tools(List.of(rawTool)).build();
        assertThatThrownBy(() -> AgentPreparationResult.builder().options(nativeOptions).build())
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("cannot attach native tools");
    }

}
