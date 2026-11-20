package quick.start.boot.agentplatform.demo;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import io.micrometer.observation.ObservationRegistry;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.metadata.EmptyUsage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import quick.start.boot.agentplatform.springai.AgentClientFactory;
import quick.start.boot.agentplatform.springai.AgentDefinition;
import quick.start.boot.agentplatform.springai.AgentExecutionLifecycle;
import quick.start.boot.agentplatform.springai.AgentRequest;
import quick.start.boot.agentplatform.springai.AgentRequestContext;
import quick.start.boot.agentplatform.springai.AgentRequestExecutor;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import reactor.core.publisher.Flux;
import tools.jackson.databind.ObjectMapper;

/** 无需外部模型；演示读取供应商报告的用量快照，而不是估算或计费。 */
public final class AgentUsageExample {

    private AgentUsageExample() {
    }

    /** 针对返回累计快照的模型使用；每次执行通过生命周期工厂创建一个实例。 */
    public static AgentExecutionLifecycle<ChatClientResponse> usageLifecycle(Consumer<Report> report) {
        return new AgentExecutionLifecycle<>() {
            private String executionId;

            private Counts latest;

            @Override
            public void onStart(AgentRequestContext context) {
                executionId = context.executionId();
            }

            @Override
            public void onResult(ChatClientResponse result) {
                var metadata = result.chatResponse().getMetadata();
                var usage = metadata == null ? null : metadata.getUsage();
                if (usage != null && !(usage instanceof EmptyUsage)) {
                    latest = new Counts(usage.getPromptTokens(), usage.getCompletionTokens(), usage.getTotalTokens());
                }
            }

            @Override
            public void onComplete() {
                report.accept(new Report(executionId, Optional.ofNullable(latest)));
            }
        };
    }

    public static void main(String[] args) {
        run().forEach(System.out::println);
    }

    static List<Report> run() {
        ChatModel model = new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                return response("ok", "explicit zero".equals(prompt.getUserMessage().getText())
                        ? new DefaultUsage(0, 0, 0) : new EmptyUsage());
            }

            @Override
            public Flux<ChatResponse> stream(Prompt prompt) {
                return Flux.just(response("a", new DefaultUsage(9, 1, 10)), response("b", new DefaultUsage(9, 4, 13)),
                        response("", new EmptyUsage()));
            }
        };
        var timeout = Duration.ofSeconds(10);
        var properties = new AgentProperties(2000, 32000, "", timeout, timeout, timeout);
        var executor = new AgentRequestExecutor(ignored -> List.of(), new ObjectMapper(), properties,
                ObservationRegistry.NOOP);
        var agent = new AgentClientFactory(executor, properties)
            .create(AgentDefinition.builder("usage", ChatClient.builder(model).build()).build());
        var reports = new CopyOnWriteArrayList<Report>();
        agent.chatResponse(AgentRequest.of("missing usage"), () -> usageLifecycle(reports::add));
        agent.chatResponse(AgentRequest.of("explicit zero"), () -> usageLifecycle(reports::add));
        agent.chatResponseStream(AgentRequest.of("stream usage"), () -> usageLifecycle(reports::add))
            .blockLast(timeout);
        return List.copyOf(reports);
    }

    private static ChatResponse response(String text, Usage usage) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))),
                ChatResponseMetadata.builder().usage(usage).build());
    }

    public record Counts(Integer inputTokens, Integer outputTokens, Integer totalTokens) {
    }

    public record Report(String executionId, Optional<Counts> usage) {
    }

}
