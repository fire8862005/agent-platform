package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.core.BoundedExecutionLoop;
import quick.start.boot.agentplatform.springai.*;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.*;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.definition.ToolDefinition;

/** 离线运行两轮任务，每轮最多两个并行子调用；所有轮次共享 scope 上限。 */
public final class ParallelAgentExample {

    private ParallelAgentExample() {
    }

    public static void main(String[] args) {
        System.out.println(run());
    }

    public static String run() {
        var registry = new InMemoryAgentRegistry();
        registry
            .register(AgentDefinition.builder("worker", model(prompt -> prompt.getUserMessage().getText())).build());
        var coordinator = model(prompt -> {
            var options = (ToolCallingChatOptions) prompt.getOptions();
            return options.getToolCallbacks().getFirst().call("{}", new ToolContext(options.getToolContext()));
        });
        registry.register(AgentDefinition.builder("coordinator", coordinator)
            .toolResolver(request -> List.of(new ParallelWorkTool()))
            .build());
        var properties = new AgentProperties(2000, 32000, "", Duration.ofSeconds(5), Duration.ofSeconds(5),
                Duration.ofSeconds(5));
        var executor = new AgentRequestExecutor(request -> List.of(), new ObjectMapper(), properties,
                ObservationRegistry.NOOP);
        var runtime = new AgentRuntime(registry, new AgentClientFactory(executor, properties));
        var answers = new ArrayList<String>();
        try (var scope = new AgentExecutionScope(Duration.ofSeconds(10), new AgentExecutionLimits(2, 4, 1), 2)) {
            var result = scope.run(round -> AgentRequest.builder("round " + round).agentId("coordinator").build(),
                    request -> runtime.chatResponse(request).chatResponse().getResult().getOutput().getText(),
                    new BoundedExecutionLoop.Continuation<String>() {
                        public boolean shouldContinue(int round, String answer) {
                            answers.add(answer);
                            return round == 0;
                        }

                        public void prepareNext(int nextRound, String previous) {
                        }
                    });
            return "rounds=" + result.executedRounds() + "; results=" + answers;
        }
    }

    private static ChatClient model(Function<Prompt, String> respond) {
        ChatModel model = prompt -> new ChatResponse(
                List.of(new Generation(new AssistantMessage(respond.apply(prompt)))));
        return ChatClient.builder(model).build();
    }

    private static final class ParallelWorkTool implements AgentDelegationTool {

        public String targetAgentId() {
            return "worker";
        }

        public ToolDefinition getToolDefinition() {
            return ToolDefinition.builder().name("parallel_work").description("并行处理两个固定子任务").inputSchema("{}").build();
        }

        public String call(String input) {
            throw new IllegalStateException("需要 Runtime ToolContext");
        }

        public String call(String input, ToolContext context) {
            var results = AgentRequestContext.fromContext(context.getContext())
                .callAgents(
                        List.of(AgentRequest.builder("first").agentId(targetAgentId()).build(),
                                AgentRequest.builder("second").agentId(targetAgentId()).build()),
                        2, AgentChildFailureMode.FAIL_FAST);
            return results.stream()
                .map(result -> ((AgentChildResult.Success) result).response()
                    .chatResponse()
                    .getResult()
                    .getOutput()
                    .getText())
                .toList()
                .toString();
        }

    }

}
