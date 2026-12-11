package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.springai.*;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import tools.jackson.databind.ObjectMapper;
import io.micrometer.observation.ObservationRegistry;
import java.util.List;
import java.util.Map;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;

/** 无外部服务的准备与动态工具示例；真实应用只需替换 ChatModel 和准备策略。 */
public final class PreparedAgentExample {

    private PreparedAgentExample() {
    }

    public static void main(String[] args) {
        System.out.println(run());
    }

    public static String run() {
        return run("Find a reference", true);
    }

    public static String run(String message, boolean lookupAllowed) {
        ChatModel model = new ChatModel() {
            public ChatResponse call(Prompt prompt) {
                var options = (ToolCallingChatOptions) prompt.getOptions();
                var names = options.getToolCallbacks().stream().map(tool -> tool.getToolDefinition().name()).toList();
                return new ChatResponse(
                        List.of(new Generation(new AssistantMessage("system=" + prompt.getSystemMessage().getText()
                                + "; tools=" + names + "; user=" + prompt.getUserMessage().getText()))));
            }
        };
        ToolCallback lookup = new ToolCallback() {
            public ToolDefinition getToolDefinition() {
                return ToolDefinition.builder()
                    .name("lookup")
                    .description("Read a permitted reference")
                    .inputSchema("{}")
                    .build();
            }

            public String call(String input) {
                return "reference";
            }
        };
        var properties = new AgentProperties(2000, 32000, "", java.time.Duration.ofMinutes(3),
                java.time.Duration.ofSeconds(60), java.time.Duration.ofSeconds(60));
        var executor = new AgentRequestExecutor(ignored -> List.of(), new ObjectMapper(), properties,
                ObservationRegistry.NOOP);
        var factory = new AgentClientFactory(executor, properties);
        var registry = new InMemoryAgentRegistry();
        registry.register(factory.builder("reference", ChatClient.builder(model))
            .toolResolver(request -> Boolean.TRUE.equals(request.context().get("lookupAllowed")) ? List.of(lookup)
                    : List.of())
            .build());
        var runtime = new AgentRuntime(registry, properties);
        var references = List.of("reference: a local note");
        var request = AgentRequest.builder(message).agentId("reference").prepare((input, context) -> {
            context.ensureActive();
            // 权限来自服务端准备结果，检索命中不能授予工具权限。
            var permittedReferences = lookupAllowed ? references : List.<String>of();
            return AgentPreparationResult.builder()
                .system(new SystemMessage("Use permitted references"))
                .user(new org.springframework.ai.chat.messages.UserMessage(input.message()
                        + (permittedReferences.isEmpty() ? "" : "\n" + String.join("\n", permittedReferences))))
                .toolContext(Map.of("lookupAllowed", lookupAllowed))
                .build();
        }).build();
        return runtime.chatResponse(request).chatResponse().getResult().getOutput().getText();
    }

}
