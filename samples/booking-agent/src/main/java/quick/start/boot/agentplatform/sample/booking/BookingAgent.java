package quick.start.boot.agentplatform.sample.booking;

import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tokenizer.JTokkitTokenCountEstimator;
import quick.start.boot.agentplatform.springai.AgentClient;
import quick.start.boot.agentplatform.springai.AgentClientFactory;
import quick.start.boot.agentplatform.springai.AgentDefinition;
import quick.start.boot.agentplatform.springai.AgentRequestExecutor;
import quick.start.boot.agentplatform.springai.AgentRequestValidationException;
import quick.start.boot.agentplatform.springai.AgentStreamEvent;
import quick.start.boot.agentplatform.springai.AgentStreamExecution;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import quick.start.boot.agentplatform.springai.context.*;
import quick.start.boot.agentplatform.state.*;
import tools.jackson.databind.ObjectMapper;
import io.micrometer.observation.ObservationRegistry;
import reactor.core.publisher.Flux;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 一个已认证任务的运行入口；Web 层负责认证并解析 owner，模型不能选择 owner。 */
public final class BookingAgent {

    private static final String AGENT_ID = "booking";

    private static final int HISTORY_MESSAGES = 10;

    private static final int MAX_OUTPUT_TOKENS = 512;

    private static final int MAX_MESSAGE_LENGTH = 2000;

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final AgentProperties STANDALONE_PROPERTIES = new AgentProperties(2000, 32000, "",
            Duration.ofMinutes(1), Duration.ofSeconds(30), Duration.ofSeconds(10));

    private static final AgentClientFactory STANDALONE_CLIENT_FACTORY = createStandaloneClientFactory();

    private final TaskAgentSupport<BookingTask> taskAgent;

    private final AgentClient client;

    public record Dependencies(TaskStateStore<BookingTask> store, BookingService service) {
        public Dependencies {
            Objects.requireNonNull(store, "store");
            Objects.requireNonNull(service, "service");
        }
    }

    public BookingAgent(Dependencies dependencies, ChatModel model) {
        this(dependencies, model, MessageWindowChatMemory.builder().maxMessages(HISTORY_MESSAGES).build());
    }

    public BookingAgent(Dependencies dependencies, ChatModel model, ChatMemory memory) {
        this(dependencies, model, memory, standaloneClientFactory());
    }

    public BookingAgent(Dependencies dependencies, ChatModel model, ChatMemory memory,
            AgentClientFactory clientFactory) {
        taskAgent = TaskAgentSupport.of(dependencies.store(), BookingAgent::project);
        var chatClient = ChatClient.builder(model)
            .defaultSystem("依据当前任务状态协助订票。只能提交已确认方案；UNCERTAIN 表示待核实，不能宣称已出票。"
                    + "订票约束修改工具只有返回 applied 才代表变更成功；返回 clarification_required、conflict 或 rejected 时，必须按工具结果向用户澄清或说明，"
                    + "明确未完成的变更没有生效，不得推断缺失字段或声称已更新。请根据完整对话识别用户意图和字段；本轮涉及约束变更时调用 amend_booking_constraints，"
                    + "只提交 schema 中注册且用户本轮明确提到的字段，字段格式遵从 description，并使用 status、value、evidence 结构化表达；status 必须严格使用 PROVIDED、MISSING、AMBIGUOUS、UNCHANGED 之一。PROVIDED 必须有明确值，"
                    + "MISSING 表示用户要求修改但未给值，AMBIGUOUS 表示有多个可能解释，UNCHANGED 表示用户明确要求保留；每个 evidence 必须逐字摘自本轮用户消息，不能编造。"
                    + "日期 value 必须逐字摘录用户本轮说的日期表达，不得自行推断、计算或改写；是否支持非 ISO 格式由业务注册的 date 字段 normalizer 决定。单一日期表达按原文提交，由工具校验；日期存在多种解释时提交 AMBIGUOUS。"
                    + "不确定或存在多个解释时提交 AMBIGUOUS，等待用户确认。")
            .defaultOptions(ToolCallingChatOptions.builder().maxTokens(MAX_OUTPUT_TOKENS))
            .defaultAdvisors(MessageChatMemoryAdvisor.builder(Objects.requireNonNull(memory, "memory")).build());
        taskAgent.configure(chatClient, new ContextBudgetAdvisor(new ContextBudget(8192, MAX_OUTPUT_TOKENS, 512),
                new TextPromptTokenEstimator(new JTokkitTokenCountEstimator())));
        var configuredClient = chatClient.build();
        var callback = BookingTool.create(dependencies.service(), taskAgent);
        var patchCallback = BookingPatchTool.create(dependencies.service(), taskAgent);
        var definition = AgentDefinition.builder(AGENT_ID, configuredClient)
            .toolResolver(request -> List.of(callback, patchCallback))
            .build();
        this.client = Objects.requireNonNull(clientFactory, "clientFactory").create(definition);
    }

    public AgentClient.Answer answer(TaskKey owner, String message) {
        return answer(owner, null, message);
    }

    public AgentClient.Answer answer(TaskKey owner, String conversationId, String message) {
        validateRequest(conversationId, message);
        return client.answer(taskAgent.request(owner, conversationId, message));
    }

    public Flux<AgentStreamEvent> answerStream(TaskKey owner, String message) {
        return answerStream(owner, null, message);
    }

    public Flux<AgentStreamEvent> answerStream(TaskKey owner, String conversationId, String message) {
        validateRequest(conversationId, message);
        return client.answerStream(taskAgent.request(owner, conversationId, message));
    }

    public AgentStreamExecution streamExecution(TaskKey owner, String conversationId, String message) {
        validateRequest(conversationId, message);
        return client.streamExecution(taskAgent.request(owner, conversationId, message));
    }

    static AgentClientFactory standaloneClientFactory() {
        return STANDALONE_CLIENT_FACTORY;
    }

    private static AgentClientFactory createStandaloneClientFactory() {
        var executor = new AgentRequestExecutor(ignored -> List.of(), JSON, STANDALONE_PROPERTIES,
                ObservationRegistry.NOOP);
        return new AgentClientFactory(executor, STANDALONE_PROPERTIES);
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

    private void validateRequest(String conversationId, String message) {
        if (conversationId != null && conversationId.isBlank())
            throw new IllegalArgumentException("conversationId must not be blank");
        if (message == null || message.isBlank() || message.length() > MAX_MESSAGE_LENGTH)
            throw new AgentRequestValidationException("问题长度必须为 1–" + MAX_MESSAGE_LENGTH + " 字符");
    }

}
