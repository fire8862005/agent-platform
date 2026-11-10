package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.springai.AgentRequest;
import quick.start.boot.agentplatform.springai.AgentClient;
import quick.start.boot.agentplatform.springai.AgentRequestExecutor;
import quick.start.boot.agentplatform.springai.AgentRequestValidationException;
import quick.start.boot.agentplatform.springai.AgentToolRequest;
import quick.start.boot.agentplatform.springai.EvidencePolicy;
import java.util.List;
import java.util.stream.Stream;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;

/** 业务自己构造 Spring AI 请求，框架只提供可组合的执行增强。 */
@Service
public class NativeAgentService {

    private final ChatClient client;

    private final AgentRequestExecutor executor;

    private final AgentClient agentClient;

    private final ToolCallbackProvider localTools;

    private final ToolCallbackProvider remoteTools;

    private final ChatMemory memory;

    private final EvidencePolicy evidencePolicy;

    public NativeAgentService(ChatClient client, AgentRequestExecutor executor, AgentClient agentClient,
            @Qualifier("localCustomerTools") ToolCallbackProvider localTools,
            @Qualifier("remoteCustomerTools") ToolCallbackProvider remoteTools, ChatMemory memory,
            EvidencePolicy evidencePolicy) {
        this.client = client;
        this.executor = executor;
        this.agentClient = agentClient;
        this.localTools = localTools;
        this.remoteTools = remoteTools;
        this.memory = memory;
        this.evidencePolicy = evidencePolicy;
    }

    public ExecutionResult<ChatResponse> response(String message) {
        return executor.call(execution -> {
            ChatResponse response = client.prompt().user(message).call().chatResponse();
            return new ExecutionResult<>(execution.executionId(), response, execution.evidence());
        });
    }

    public ExecutionResult<Summary> entity(String message) {
        return executor.call(execution -> {
            Summary summary = client.prompt()
                .system("将用户输入概括为 title 和 summary 两个字段。")
                .user(message)
                .call()
                .entity(Summary.class);
            return new ExecutionResult<>(execution.executionId(), summary, execution.evidence());
        });
    }

    public Flux<ChatResponse> stream(String message) {
        return executor.stream(execution -> client.prompt().user(message).stream().chatResponse());
    }

    public ExecutionResult<ChatResponse> selectedTools(AgentQuestion question) {
        return executor.call(execution -> {
            ChatResponse response = client.prompt()
                .user(question.message())
                .toolCallbacks(execution.selectTools(new AgentToolRequest(question.message(), question.toolContext())))
                .toolContext(question.toolContext())
                .call()
                .chatResponse();
            return new ExecutionResult<>(execution.executionId(), response, execution.evidence());
        });
    }

    public ExecutionResult<ChatResponse> callback(String message) {
        return executor.call(execution -> {
            ChatResponse response = client.prompt()
                .user(message)
                .toolCallbacks(execution.wrap(localTools.getToolCallbacks()[0]))
                .toolContext(java.util.Map.of("source", "demo-callback"))
                .call()
                .chatResponse();
            return new ExecutionResult<>(execution.executionId(), response, execution.evidence());
        });
    }

    public ExecutionResult<ChatResponse> provider(String message) {
        return executor.call(execution -> {
            ChatResponse response = client.prompt()
                .user(message)
                .toolCallbacks(execution.wrap(remoteTools))
                .call()
                .chatResponse();
            return new ExecutionResult<>(execution.executionId(), response, execution.evidence());
        });
    }

    public AgentClient.Answer configured(Conversation question) {
        if (question.conversationId() == null || question.conversationId().isBlank()) {
            throw new AgentRequestValidationException("conversationId 不能为空");
        }
        if (question.memoryConversationId() == null || question.memoryConversationId().isBlank()) {
            throw new AgentRequestValidationException("memoryConversationId 不能为空");
        }
        List<Message> history = question.history() == null ? List.of() : question.history()
            .stream()
            .flatMap(turn -> Stream.<Message>of(new UserMessage(turn.user()), new AssistantMessage(turn.assistant())))
            .toList();
        // 历史和会话归属由业务管理；示例未接认证，不能将请求体中的 ID 当作授权。
        return agentClient.answer(AgentRequest.builder(question.message())
            .conversationId(question.conversationId())
            .memoryConversationId(question.memoryConversationId())
            .configure(request -> request.system("结合会话内容简洁回答；工具证据状态由实际执行决定。")
                .messages(history)
                .options(ChatOptions.builder().temperature(0.1).maxTokens(256).build())
                .advisors(MessageChatMemoryAdvisor.builder(memory).build(), new MemoryPolicyAdvisor(evidencePolicy)))
            .build());
    }

    public record Summary(String title, String summary) {
    }

    public record Turn(String user, String assistant) {
    }

    public record Conversation(String message, String conversationId, String memoryConversationId, List<Turn> history) {
    }

}
