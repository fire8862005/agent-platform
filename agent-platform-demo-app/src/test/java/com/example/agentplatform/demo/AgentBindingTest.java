package com.example.agentplatform.demo;

import com.example.agentplatform.springai.*;
import com.example.agentplatform.springai.config.AgentProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.*;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.definition.ToolDefinition;
import reactor.core.publisher.Flux;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class AgentBindingTest {

    @Test
    void independentlyBoundAgentsKeepClientToolsContextPolicyAndEvidenceIsolated() {
        var model = mock(ChatModel.class);
        var prompts = new CopyOnWriteArrayList<Prompt>();
        java.util.function.Function<Prompt, ChatResponse> respond = prompt -> {
            prompts.add(prompt);
            var options = (ToolCallingChatOptions) prompt.getOptions();
            options.getToolCallbacks().forEach(tool -> tool.call("{}", new ToolContext(options.getToolContext())));
            return new ChatResponse(List.of(new Generation(new AssistantMessage("response"))));
        };
        when(model.call(any(Prompt.class))).thenAnswer(call -> respond.apply(call.getArgument(0)));
        when(model.stream(any(Prompt.class)))
            .thenAnswer(call -> Flux.defer(() -> Flux.just(respond.apply(call.getArgument(0)))));
        var settings = new AgentProperties(2000, Duration.ofSeconds(5), Duration.ofSeconds(5), 32000, "",
                Duration.ZERO);
        var factory = new AgentChatServiceFactory(new ObjectMapper(), settings, ObservationRegistry.NOOP);
        var firstClient = ChatClient.builder(model)
            .defaultSystem("first")
            .defaultOptions(ChatOptions.builder().temperature(0.1).build())
            .build();
        var secondClient = ChatClient.builder(model)
            .defaultSystem("second")
            .defaultOptions(ChatOptions.builder().temperature(0.8).build())
            .build();
        var first = factory.create(firstClient, ToolCallbackProvider.from(tool("first.query")));
        var second = factory.create(secondClient, ToolCallbackProvider.from(tool("second.query")));
        var plain = factory.create(secondClient);
        var strict = factory.create(secondClient, request -> List.of(), new StrictEvidencePolicy());

        var a = first.answer("question", Map.of("tenant", "a"));
        var b = second.answerStream("question", Map.of("tenant", "b"))
            .ofType(AgentStreamEvent.Complete.class)
            .blockLast(Duration.ofSeconds(5))
            .result();
        assertThat(a.tools()).extracting(item -> item.tool()).containsExactly("first.query");
        assertThat(b.tools()).extracting(item -> item.tool()).containsExactly("second.query");
        assertThat(a.executionId()).isNotEqualTo(b.executionId());
        assertThat(prompts.get(0).getSystemMessage().getText()).isEqualTo("first");
        assertThat(prompts.get(1).getSystemMessage().getText()).isEqualTo("second");
        assertThat(prompts.get(0).getOptions().getTemperature()).isEqualTo(0.1);
        assertThat(prompts.get(1).getOptions().getTemperature()).isEqualTo(0.8);
        assertThat(((ToolCallingChatOptions) prompts.get(0).getOptions()).getToolContext()).containsEntry("tenant",
                "a");
        assertThat(((ToolCallingChatOptions) prompts.get(1).getOptions()).getToolContext()).containsEntry("tenant",
                "b");
        assertThat(plain.answer("question", Map.of()).tools()).isEmpty();
        assertThat(strict.answer("question", Map.of()).evidenceStatus()).isEqualTo(AnswerEvidenceStatus.BLOCKED);
        assertThat(plain.answer("question", Map.of()).evidenceStatus())
            .isEqualTo(AnswerEvidenceStatus.NO_TOOL_EVIDENCE);
    }

    private ToolCallback tool(String name) {
        return new ToolCallback() {
            public ToolDefinition getToolDefinition() {
                return ToolDefinition.builder().name(name).description(name).inputSchema("{}").build();
            }

            public String call(String input) {
                return "{}";
            }
        };
    }

}
