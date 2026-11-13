package quick.start.boot.agentplatform.sample.context;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import tools.jackson.databind.ObjectMapper;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import quick.start.boot.agentplatform.springai.*;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import static org.assertj.core.api.Assertions.*;

class ResearchHandoffTest {

    private final ObjectMapper json = new ObjectMapper();

    private final ResearchHandoff.Brief brief = new ResearchHandoff.Brief("How does memory work?",
            List.of(new ResearchHandoff.Reference("chunk-1", "Commit the completed turn atomically.")));

    @Test
    void usesManagedChildInvocationAndPassesOnlyTheStructuredBrief() throws Exception {
        var childCalls = new AtomicInteger();
        ChatModel child = prompt -> {
            childCalls.incrementAndGet();
            assertThat(prompt.getContents()).contains("chunk-1", "atomically").doesNotContain("private parent history");
            return response("{\"summary\":\"Save complete turns\",\"sourceIds\":[\"chunk-1\"]}");
        };
        String output = invoke(child);
        assertThat(json.readTree(output).get("sourceIds").get(0).asString()).isEqualTo("chunk-1");
        assertThat(childCalls).hasValue(1);
    }

    @Test
    void rejectsMalformedFindingsAndReferencesTheChildWasNotGiven() {
        assertThatThrownBy(() -> invoke(prompt -> response("{\"summary\":\"invented\",\"sourceIds\":[\"unknown\"]}")))
            .hasStackTraceContaining("unknown research source");
        assertThatThrownBy(() -> invoke(prompt -> response("plain text")))
            .hasStackTraceContaining("invalid research findings");
        assertThatThrownBy(() -> invoke(prompt -> response("{\"summary\":\"\",\"sourceIds\":[]}")))
            .hasStackTraceContaining("invalid research findings");
    }

    @Test
    void rejectsModelSuppliedIdentityOrOversizedAndEmptyBriefs() {
        var tool = new ResearchHandoff(json, brief);
        for (String input : List.of("null", "[]", "{\"agentId\":\"other\"}", " ")) {
            assertThatThrownBy(() -> tool.call(input, new org.springframework.ai.chat.model.ToolContext(Map.of())))
                .isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> tool.call("{}")).hasMessageContaining("managed ToolContext");
        assertThatThrownBy(() -> new ResearchHandoff.Brief("", brief.references()))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ResearchHandoff.Brief("question", List.of()))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ResearchHandoff.Reference("id", "x".repeat(1201)))
            .isInstanceOf(IllegalArgumentException.class);
        var mutable = new java.util.ArrayList<>(brief.references());
        var snapshot = new ResearchHandoff.Brief("question", mutable);
        mutable.clear();
        assertThat(snapshot.references()).hasSize(1);
    }

    private String invoke(ChatModel child) {
        var tool = new ResearchHandoff(json, brief);
        var properties = new AgentProperties(10_000, 10_000, "", java.time.Duration.ofSeconds(10),
                java.time.Duration.ofSeconds(5), java.time.Duration.ofSeconds(5));
        var executor = new AgentRequestExecutor(request -> List.of(), json, properties, ObservationRegistry.NOOP);
        var registry = new InMemoryAgentRegistry();
        ChatModel parent = prompt -> {
            if (prompt.getInstructions().getLast() instanceof ToolResponseMessage result) {
                return response(result.getResponses().getFirst().responseData());
            }
            return new ChatResponse(List.of(new Generation(AssistantMessage.builder()
                .content("")
                .toolCalls(List.of(new AssistantMessage.ToolCall("handoff-1", "function", "research_brief", "{}")))
                .build())));
        };
        registry.register(AgentDefinition
            .builder("coordinator",
                    ChatClient.builder(parent).defaultAdvisors(ToolCallingAdvisor.builder().build()).build())
            .toolResolver(request -> List.of(tool))
            .build());
        registry.register(AgentDefinition.builder(ResearchHandoff.TARGET, ChatClient.builder(child).build()).build());
        var runtime = new AgentRuntime(registry, new AgentClientFactory(executor, properties));
        return runtime.chatResponse(AgentRequest.builder("private parent history").agentId("coordinator").build())
            .chatResponse()
            .getResult()
            .getOutput()
            .getText();
    }

    private static ChatResponse response(String text) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
    }

}
