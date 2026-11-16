package quick.start.boot.agentplatform.sample.booking;

import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tokenizer.JTokkitTokenCountEstimator;
import quick.start.boot.agentplatform.springai.*;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import quick.start.boot.agentplatform.springai.context.*;
import quick.start.boot.agentplatform.state.*;
import tools.jackson.databind.ObjectMapper;
import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 一个已认证任务的运行入口；Web 层负责认证并解析 owner，模型不能选择 owner。 */
public final class BookingAgent {

    private static final String AGENT_ID = "booking";

    private static final int HISTORY_MESSAGES = 10;

    private static final int MAX_OUTPUT_TOKENS = 512;

    private static final ObjectMapper JSON = new ObjectMapper();

    private final TaskKey owner;

    private final TaskAgentSupport<BookingTask> taskAgent;

    private final AgentRuntime runtime;

    public record Dependencies(TaskKey owner, TaskStateStore<BookingTask> store, BookingService service) {
        public Dependencies {
            Objects.requireNonNull(owner, "owner");
            Objects.requireNonNull(store, "store");
            Objects.requireNonNull(service, "service");
        }
    }

    public BookingAgent(Dependencies dependencies, ChatModel model) {
        this(dependencies, model, MessageWindowChatMemory.builder().maxMessages(HISTORY_MESSAGES).build());
    }

    public BookingAgent(Dependencies dependencies, ChatModel model, ChatMemory memory) {
        owner = dependencies.owner();
        taskAgent = TaskAgentSupport.of(owner, dependencies.store(), BookingAgent::project);
        var client = ChatClient.builder(model)
            .defaultSystem("依据当前任务状态协助订票。只能提交已确认方案；UNCERTAIN 表示待核实，不能宣称已出票。"
                    + "订票约束修改工具若返回 clarification_required、conflict 或 rejected，应向用户澄清或说明原因，不能声称已更新。")
            .defaultOptions(ToolCallingChatOptions.builder().maxTokens(MAX_OUTPUT_TOKENS))
            .defaultAdvisors(MessageChatMemoryAdvisor.builder(Objects.requireNonNull(memory, "memory")).build());
        taskAgent.configure(client, new ContextBudgetAdvisor(new ContextBudget(8192, MAX_OUTPUT_TOKENS, 512),
                new TextPromptTokenEstimator(new JTokkitTokenCountEstimator())));
        var configuredClient = client.build();
        var callback = BookingTool.create(dependencies.service(), taskAgent);
        var patchCallback = BookingPatchTool.create(dependencies.service(), taskAgent);
        var definition = AgentDefinition.builder(AGENT_ID, configuredClient)
            .toolResolver(ignored -> List.of(callback, patchCallback))
            .build();
        var registry = new InMemoryAgentRegistry();
        registry.register(definition);
        var properties = new AgentProperties(2000, 32000, "", Duration.ofMinutes(1), Duration.ofSeconds(30),
                Duration.ofSeconds(10));
        var executor = new AgentRequestExecutor(ignored -> List.of(), JSON, properties, ObservationRegistry.NOOP);
        runtime = new AgentRuntime(registry, new AgentClientFactory(executor, properties));
    }

    public AgentClient.Answer answer(String conversationId, String message) {
        return runtime.answer(taskAgent.request(message)
            .agentId(AGENT_ID)
            .conversationId(conversationId)
            .memoryConversationId(conversationId)
            .build());
    }

    private static String project(TaskSnapshot<BookingTask> snapshot) {
        var task = snapshot.state();
        var trip = task.constraints().trip();
        try {
            return JSON.writeValueAsString(Map.of("version", snapshot.version(), "phase", task.phase().name(), "date",
                    trip.date().toString(), "origin", trip.origin(), "destination", trip.destination(), "maxTotalCny",
                    task.constraints().maxTotalCny().toPlainString(), "orderId",
                    Objects.requireNonNullElse(task.orderId(), "")));
        }
        catch (tools.jackson.core.JacksonException error) {
            throw new IllegalStateException("cannot project task", error);
        }
    }

}
