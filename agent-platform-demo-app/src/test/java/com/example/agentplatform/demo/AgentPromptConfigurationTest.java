package com.example.agentplatform.demo;

import com.example.agentplatform.springai.AgentChatService;
import com.example.agentplatform.springai.AgentStreamEvent;
import com.example.agentplatform.springai.AgentRequestExecutor;
import com.example.agentplatform.springai.AnswerEvidenceStatus;
import com.example.agentplatform.springai.EvidencePolicy;
import com.example.agentplatform.springai.config.AgentProperties;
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

    private AgentChatService service() {
        var client = ChatClient.builder(model)
            .defaultSystem("default-system")
            .defaultOptions(ChatOptions.builder().temperature(0.7).maxTokens(1024).build())
            .defaultAdvisors(defaults)
            .build();
        when(model.call(any(Prompt.class))).thenAnswer(invocation -> respond(invocation.getArgument(0)));
        when(model.stream(any(Prompt.class)))
            .thenAnswer(invocation -> Flux.defer(() -> Flux.just(respond(invocation.getArgument(0)))));
        var properties = new AgentProperties(2000, Duration.ofSeconds(5), Duration.ofMinutes(3), 32000, "测试",
                Duration.ZERO);
        var executor = new AgentRequestExecutor(request -> {
            assertThat(request.context()).containsEntry("tenant", "tenant-a");
            return List.of(tool);
        }, new ObjectMapper(), properties, ObservationRegistry.NOOP);
        return new AgentChatService(client, executor, properties, new EvidencePolicy());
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
        var result = streaming ? agent.answerStream("查询订单", context, configure)
            .ofType(AgentStreamEvent.Complete.class)
            .blockLast(Duration.ofSeconds(5))
            .result() : agent.answer("查询订单", context, configure);

        assertThat(result.evidenceStatus()).isEqualTo(AnswerEvidenceStatus.TOOL_RESULT_AVAILABLE);
        assertThat(result.tools()).hasSize(1);
        assertThat(result.executionId()).isNotBlank();
        assertThat(toolContext.get()).containsEntry("tenant", "tenant-a");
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

        agent.answer("再次查询", context);
        assertThat(advisor.requests).hasSize(1);
        var next = defaults.requests.getLast();
        assertThat(next.prompt().getSystemMessage().getText()).isEqualTo("default-system");
        assertThat(next.prompt().getOptions().getTemperature()).isEqualTo(0.7);
        assertThat(next.context()).doesNotContainKey("conversationId");
        assertThat(next.prompt().getInstructions()).extracting(message -> message.getText())
            .doesNotContain("之前的问题", "之前的回答");
    }

    @Test
    void streamingSubscriptionsHaveIndependentConfigurationEvidenceAndContextSnapshot() {
        var agent = service();
        var context = new LinkedHashMap<String, Object>(Map.of("tenant", "tenant-a"));
        var stream = agent.answerStream("查询", context, prompt -> prompt.system("request-system"));
        context.put("tenant", "tenant-b");

        var first = stream.ofType(AgentStreamEvent.Complete.class).blockLast(Duration.ofSeconds(5)).result();
        var second = stream.ofType(AgentStreamEvent.Complete.class).blockLast(Duration.ofSeconds(5)).result();

        assertThat(first.executionId()).isNotEqualTo(second.executionId());
        assertThat(first.tools()).hasSize(1);
        assertThat(second.tools()).hasSize(1);
        assertThat(toolContext.get()).containsEntry("tenant", "tenant-a");
        assertThat(defaults.requests).hasSize(2)
            .allSatisfy(
                    request -> assertThat(request.prompt().getSystemMessage().getText()).isEqualTo("request-system"));
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void nativeToolAndContextMergingDoesNotWrapAdditionalTools(boolean streaming) {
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

        var result = streaming ? agent.answerStream("查询", context, configure)
            .ofType(AgentStreamEvent.Complete.class)
            .blockLast(Duration.ofSeconds(5))
            .result() : agent.answer("查询", context, configure);

        var options = (ToolCallingChatOptions) defaults.requests.getFirst().prompt().getOptions();
        assertThat(options.getToolCallbacks()).extracting(callback -> callback.getToolDefinition().name())
            .containsExactlyInAnyOrder("test.query", "extra.query");
        assertThat(options.getToolContext()).containsEntry("tenant", "tenant-a")
            .containsEntry("businessKey", "business-value");
        verify(additional).call(any(String.class), any(ToolContext.class));
        assertThat(result.tools()).extracting(evidence -> evidence.tool()).containsExactly("test.query");
    }

    private static final class RecordingAdvisor implements BaseAdvisor {

        private final List<ChatClientRequest> requests = new CopyOnWriteArrayList<>();

        @Override
        public ChatClientRequest before(ChatClientRequest request, AdvisorChain chain) {
            requests.add(request);
            return request;
        }

        @Override
        public ChatClientResponse after(ChatClientResponse response, AdvisorChain chain) {
            return response;
        }

        @Override
        public int getOrder() {
            return 0;
        }

    }

}
