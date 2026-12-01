package quick.start.boot.agentplatform.sample.customersupport;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import io.micrometer.observation.ObservationRegistry;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tokenizer.JTokkitTokenCountEstimator;
import org.springframework.ai.tool.ToolCallback;
import quick.start.boot.agentplatform.springai.AgentClientFactory;
import quick.start.boot.agentplatform.springai.AgentConversations;
import quick.start.boot.agentplatform.springai.AgentRequestExecutor;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import quick.start.boot.agentplatform.springai.context.ContextBudget;
import quick.start.boot.agentplatform.springai.context.ContextBudgetAdvisor;
import quick.start.boot.agentplatform.springai.context.TextPromptTokenEstimator;
import reactor.core.scheduler.Schedulers;
import tools.jackson.databind.ObjectMapper;

/**
 * 离线客服样例，使用预设响应的模型驱动真实的 Advisor 和工具调用循环。
 */
public final class CustomerSupportDemo {

    private CustomerSupportDemo() {
    }

    public static void main(String[] args) {
        try {
            run();
        }
        finally {
            // 调度器属于本独立样例进程，由样例负责关闭。
            Schedulers.shutdownNow();
        }
    }

    private static void run() {
        var budget = new ContextBudgetAdvisor(new ContextBudget(4096, CustomerSupportAgent.OUTPUT_TOKENS, 256),
                new TextPromptTokenEstimator(new JTokkitTokenCountEstimator()));
        var support = create(CustomerSupportDemo::respond, MessageWindowChatMemory.builder().maxMessages(8).build(),
                SupportKnowledge.demo(), budget);
        var caller = new AgentConversations.Key("shop", "bob", "demo-conversation");
        var json = new ObjectMapper();
        System.out.println(json.writeValueAsString(Map.of("route", "refund", "result",
                support.refundPolicy(caller, "How long do I have to return my item?"))));
        System.out.println(json.writeValueAsString(Map.of("route", "troubleshoot", "result",
                support.troubleshoot(caller, "The router does not turn on. What should I check?"))));
    }

    static CustomerSupportAgent create(ChatModel model, ChatMemory memory, SupportKnowledge knowledge,
            ContextBudgetAdvisor budget) {
        return new CustomerSupportAgent(factory(), model, memory, knowledge, budget);
    }

    static AgentClientFactory factory() {
        var settings = new AgentProperties(2000, 32000, "", Duration.ofSeconds(30), Duration.ofSeconds(10),
                Duration.ofSeconds(5));
        var executor = new AgentRequestExecutor(request -> List.of(), new ObjectMapper(), settings,
                ObservationRegistry.NOOP);
        return new AgentClientFactory(executor, settings);
    }

    private static ChatResponse respond(Prompt prompt) {
        if (toolNames(prompt).isEmpty()) {
            return text("Eligible purchases can be returned within 14 days of delivery.");
        }
        if (prompt.getInstructions().stream().anyMatch(ToolResponseMessage.class::isInstance)) {
            return text("Check whether the router's power cable and outlet are working.");
        }
        return search("{\"query\":\"router\"}");
    }

    static List<String> toolNames(Prompt prompt) {
        if (prompt.getOptions() instanceof ToolCallingChatOptions options) {
            return options.getToolCallbacks()
                .stream()
                .map(ToolCallback::getToolDefinition)
                .map(definition -> definition.name())
                .toList();
        }
        return List.of();
    }

    static ChatResponse search(String arguments) {
        return response(AssistantMessage.builder()
            .content("")
            .toolCalls(List.of(new AssistantMessage.ToolCall("manual-call", "function",
                    CustomerSupportAgent.MANUAL_TOOL, arguments)))
            .build());
    }

    static ChatResponse text(String text) {
        return response(new AssistantMessage(text));
    }

    private static ChatResponse response(AssistantMessage message) {
        return new ChatResponse(List.of(new Generation(message)));
    }

}
