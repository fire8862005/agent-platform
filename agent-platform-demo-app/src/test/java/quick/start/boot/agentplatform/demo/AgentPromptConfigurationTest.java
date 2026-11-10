package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.springai.AgentClientFactory;
import quick.start.boot.agentplatform.springai.AgentDefinition;
import quick.start.boot.agentplatform.springai.AgentRequest;
import quick.start.boot.agentplatform.springai.AgentClient;
import quick.start.boot.agentplatform.springai.AgentStreamEvent;
import quick.start.boot.agentplatform.springai.AgentRequestExecutor;
import quick.start.boot.agentplatform.springai.AgentRequestContext;
import quick.start.boot.agentplatform.core.EvidenceRecord;
import quick.start.boot.agentplatform.core.ToolEvidence;
import quick.start.boot.agentplatform.springai.AnswerEvidenceStatus;
import quick.start.boot.agentplatform.springai.EvidencePolicy;
import quick.start.boot.agentplatform.springai.StrictEvidencePolicy;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.observation.ObservationRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.ai.chat.client.advisor.api.AdvisorChain;
import org.springframework.ai.chat.client.advisor.api.BaseAdvisor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.core.io.ByteArrayResource;
import reactor.core.publisher.Flux;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class AgentPromptConfigurationTest {

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void finalEvidencePolicyDoesNotInstallAnAdvisorOrRewriteApplicationMemory(boolean streaming) {
        var model = mock(ChatModel.class);
        var response = new ChatResponse(List.of(new Generation(new AssistantMessage("应用允许保存的模型正文"))));
        when(model.call(any(Prompt.class))).thenReturn(response);
        when(model.stream(any(Prompt.class))).thenReturn(Flux.just(response));
        var memory = MessageWindowChatMemory.builder().build();
        var client = ChatClient.builder(model)
            .defaultAdvisors(MessageChatMemoryAdvisor.builder(memory).build())
            .build();
        var properties = new AgentProperties(2000, 32000, "", Duration.ofMinutes(3), Duration.ofSeconds(5),
                Duration.ofSeconds(5));
        var executor = new AgentRequestExecutor(ignored -> List.of(), new ObjectMapper(), properties,
                ObservationRegistry.NOOP);
        var agent = new AgentClientFactory(executor, properties).create(AgentDefinition.builder("test", client)
            .toolResolver(ignored -> List.of())
            .evidencePolicy(new StrictEvidencePolicy())
            .build());
        Consumer<ChatClient.ChatClientRequestSpec> configure = prompt -> prompt
            .advisors(spec -> spec.param(ChatMemory.CONVERSATION_ID, "application-memory"));
        var result = streaming ? agent.answerStream(AgentRequest.builder("问题").configure(configure).build())
            .ofType(AgentStreamEvent.Complete.class)
            .blockLast(Duration.ofSeconds(5))
            .result() : agent.answer(AgentRequest.builder("问题").configure(configure).build());

        assertThat(result.evidenceStatus()).isEqualTo(AnswerEvidenceStatus.BLOCKED);
        assertThat(memory.get("application-memory")).extracting(message -> message.getText()).contains("应用允许保存的模型正文");
    }

    private final ChatModel model = mock(ChatModel.class);

    private final RecordingAdvisor defaults = new RecordingAdvisor();

    private final AtomicReference<Map<String, Object>> toolContext = new AtomicReference<>();

    private final ToolCallback tool = new ToolCallback() {
        @Override
        public ToolDefinition getToolDefinition() {
            return ToolDefinition.builder().name("test.query").description("查询").inputSchema("{}").build();
        }

        @Override
        public String call(String input) {
            return "{}";
        }

        @Override
        public String call(String input, ToolContext context) {
            toolContext.set(context.getContext());
            return call(input);
        }
    };

    private AgentClient service() {
        var client = ChatClient.builder(model)
            .defaultSystem("default-system")
            .defaultOptions(ChatOptions.builder().temperature(0.7).maxTokens(1024).build())
            .defaultAdvisors(defaults)
            .build();
        when(model.call(any(Prompt.class))).thenAnswer(invocation -> respond(invocation.getArgument(0)));
        when(model.stream(any(Prompt.class)))
            .thenAnswer(invocation -> Flux.defer(() -> Flux.just(respond(invocation.getArgument(0)))));
        var properties = new AgentProperties(2000, 32000, "测试", Duration.ofMinutes(3), Duration.ofSeconds(5),
                Duration.ofSeconds(5));
        var executor = new AgentRequestExecutor(request -> {
            assertThat(request.context()).containsEntry("tenant", "tenant-a");
            return List.of(tool);
        }, new ObjectMapper(), properties, ObservationRegistry.NOOP);
        return new AgentClientFactory(executor, properties)
            .create(AgentDefinition.builder("test", client).toolResolver(request -> {
                assertThat(request.context()).containsEntry("tenant", "tenant-a");
                return List.of(tool);
            }).evidencePolicy(new EvidencePolicy()).build());
    }

    private ChatResponse respond(Prompt prompt) {
        var options = (ToolCallingChatOptions) prompt.getOptions();
        assertThat(options.getToolCallbacks()).extracting(callback -> callback.getToolDefinition().name())
            .contains("test.query");
        for (ToolCallback callback : options.getToolCallbacks()) {
            callback.call("{}", new ToolContext(options.getToolContext()));
        }
        return new ChatResponse(List.of(new Generation(new AssistantMessage("模型摘要"))));
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void requestConfigurationReachesModelAndAdvisorsWithoutBypassingEvidence(boolean streaming) {
        var agent = service();
        var advisor = new RecordingAdvisor();
        var options = ChatOptions.builder().temperature(0.1).maxTokens(128).build();
        var system = new ByteArrayResource("{domain}-system".getBytes(StandardCharsets.UTF_8));
        Consumer<ChatClient.ChatClientRequestSpec> configure = prompt -> prompt
            .system(spec -> spec.text(system, StandardCharsets.UTF_8).param("domain", "order"))
            .messages(new UserMessage("之前的问题"), new AssistantMessage("之前的回答"))
            .options(options)
            .advisors(advisor)
            .advisors(spec -> spec.param("conversationId", "conversation-a"));

        var context = Map.<String, Object>of("tenant", "tenant-a");
        var result = streaming
                ? agent.answerStream(AgentRequest.builder("查询订单").toolContext(context).configure(configure).build())
                    .ofType(AgentStreamEvent.Complete.class)
                    .blockLast(Duration.ofSeconds(5))
                    .result()
                : agent.answer(AgentRequest.builder("查询订单").toolContext(context).configure(configure).build());

        assertThat(result.evidenceStatus()).isEqualTo(AnswerEvidenceStatus.TOOL_RESULT_AVAILABLE);
        assertThat(result.evidence()).hasSize(1);
        assertThat(result.executionId()).isNotBlank();
        assertThat(toolContext.get()).containsEntry("tenant", "tenant-a");
        assertThat(toolContext.get().get(AgentRequestContext.ADVISOR_CONTEXT_KEY))
            .isInstanceOf(AgentRequestContext.class);
        assertThat(defaults.requests).hasSize(1);
        assertThat(advisor.requests).hasSize(1);
        var request = defaults.requests.getFirst();
        assertThat(request.prompt().getSystemMessage().getText()).isEqualTo("order-system");
        assertThat(request.prompt().getUserMessage().getText()).isEqualTo("查询订单");
        assertThat(request.prompt().getInstructions()).extracting(message -> message.getText())
            .containsSubsequence("之前的问题", "之前的回答", "查询订单");
        assertThat(request.prompt().getOptions().getTemperature()).isEqualTo(0.1);
        assertThat(request.prompt().getOptions().getMaxTokens()).isEqualTo(128);
        assertThat(request.context()).containsEntry("conversationId", "conversation-a");
        var execution = AgentRequestContext.from(request);
        assertThat(execution.executionId()).isEqualTo(result.executionId());
        assertThat(defaults.initialEvidence.getFirst()).isEmpty();

        agent.answer(AgentRequest.builder("再次查询").toolContext(context).build());
        assertThat(advisor.requests).hasSize(1);
        var next = defaults.requests.getLast();
        assertThat(next.prompt().getSystemMessage().getText()).isEqualTo("default-system");
        assertThat(next.prompt().getOptions().getTemperature()).isEqualTo(0.7);
        assertThat(next.context()).doesNotContainKey("conversationId");
        assertThat(next.context().get(AgentRequestContext.ADVISOR_CONTEXT_KEY)).isNotSameAs(execution);
        assertThat(defaults.initialEvidence.getLast()).isEmpty();
        assertThat(next.prompt().getInstructions()).extracting(message -> message.getText())
            .doesNotContain("之前的问题", "之前的回答");
    }

    @Test
    void streamingSubscriptionsHaveIndependentConfigurationEvidenceAndContextSnapshot() {
        var agent = service();
        var context = new LinkedHashMap<String, Object>(Map.of("tenant", "tenant-a"));
        var stream = agent.answerStream(AgentRequest.builder("查询")
            .toolContext(context)
            .configure(prompt -> prompt.system("request-system"))
            .build());
        context.put("tenant", "tenant-b");

        var first = stream.ofType(AgentStreamEvent.Complete.class).blockLast(Duration.ofSeconds(5)).result();
        var second = stream.ofType(AgentStreamEvent.Complete.class).blockLast(Duration.ofSeconds(5)).result();

        assertThat(first.executionId()).isNotEqualTo(second.executionId());
        assertThat(first.evidence()).hasSize(1);
        assertThat(second.evidence()).hasSize(1);
        assertThat(toolContext.get()).containsEntry("tenant", "tenant-a");
        assertThat(defaults.requests).hasSize(2)
            .allSatisfy(
                    request -> assertThat(request.prompt().getSystemMessage().getText()).isEqualTo("request-system"));
        assertThat(defaults.requests).extracting(request -> AgentRequestContext.from(request).executionId())
            .containsExactly(first.executionId(), second.executionId());
        assertThat(defaults.initialEvidence).allSatisfy(evidence -> assertThat(evidence).isEmpty());
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void textRequestsRejectUnselectedAdditionalToolsAndKeepExplicitContext(boolean streaming) {
        var agent = service();
        var context = Map.<String, Object>of("tenant", "tenant-a");
        var additional = mock(ToolCallback.class);
        when(additional.getToolDefinition())
            .thenReturn(ToolDefinition.builder().name("extra.query").description("额外工具").inputSchema("{}").build());
        when(additional.call(any(String.class), any(ToolContext.class))).thenReturn("{}");
        Consumer<ChatClient.ChatClientRequestSpec> configure = prompt -> prompt
            .options(ToolCallingChatOptions.builder().temperature(0.1).build())
            .toolCallbacks(additional)
            .toolContext(Map.of("tenant", "tenant-b", "businessKey", "business-value"));

        var result = streaming
                ? agent.answerStream(AgentRequest.builder("查询").toolContext(context).configure(configure).build())
                    .ofType(AgentStreamEvent.Complete.class)
                    .blockLast(Duration.ofSeconds(5))
                    .result()
                : agent.answer(AgentRequest.builder("查询").toolContext(context).configure(configure).build());

        var options = (ToolCallingChatOptions) defaults.requests.getFirst().prompt().getOptions();
        assertThat(options.getToolCallbacks()).extracting(callback -> callback.getToolDefinition().name())
            .containsExactly("test.query");
        assertThat(options.getToolContext()).containsEntry("tenant", "tenant-a")
            .containsEntry("businessKey", "business-value");
        verify(additional, never()).call(any(String.class), any(ToolContext.class));
        assertThat(result.evidence()).singleElement()
            .isInstanceOfSatisfying(ToolEvidence.class,
                    evidence -> assertThat(evidence.tool()).isEqualTo("test.query"));
    }

    private static final class RecordingAdvisor implements BaseAdvisor {

        private final List<ChatClientRequest> requests = new CopyOnWriteArrayList<>();

        private final List<List<EvidenceRecord>> initialEvidence = new CopyOnWriteArrayList<>();

        private final List<List<EvidenceRecord>> finalEvidence = new CopyOnWriteArrayList<>();

        @Override
        public ChatClientRequest before(ChatClientRequest request, AdvisorChain chain) {
            requests.add(request);
            var execution = AgentRequestContext.from(request);
            initialEvidence.add(execution.evidence());
            return request;
        }

        @Override
        public ChatClientResponse after(ChatClientResponse response, AdvisorChain chain) {
            var execution = AgentRequestContext.fromContext(response.context());
            finalEvidence.add(execution.evidence());
            return response;
        }

        @Override
        public int getOrder() {
            return 0;
        }

    }

}
