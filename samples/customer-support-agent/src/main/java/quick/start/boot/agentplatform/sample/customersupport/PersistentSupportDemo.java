package quick.start.boot.agentplatform.sample.customersupport;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.tokenizer.JTokkitTokenCountEstimator;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import quick.start.boot.agentplatform.conversation.ConversationHistoryStore.Key;
import quick.start.boot.agentplatform.conversation.JdbcConversationHistoryStore;
import quick.start.boot.agentplatform.springai.context.ContextBudget;
import quick.start.boot.agentplatform.springai.context.ContextBudgetAdvisor;
import quick.start.boot.agentplatform.springai.context.TextPromptTokenEstimator;
import reactor.core.publisher.Flux;
import tools.jackson.databind.ObjectMapper;

/** 离线演示文件型 H2、多轮授权检索和公开 SSE，无需模型服务。 */
public final class PersistentSupportDemo {

    private PersistentSupportDemo() {
    }

    public static void main(String[] args) throws Exception {
        var database = Path.of("target", "customer-support-history").toAbsolutePath().normalize();
        Files.createDirectories(database.getParent());
        var dataSource = new DriverManagerDataSource("jdbc:h2:file:" + database, "sa", "");
        new ResourceDatabasePopulator(new ClassPathResource("agent-conversation-schema.sql")).execute(dataSource);
        var history = new JdbcConversationHistoryStore(dataSource);
        var budget = new ContextBudgetAdvisor(new ContextBudget(8192, 128, 0),
                new TextPromptTokenEstimator(new JTokkitTokenCountEstimator()));
        var support = new PersistentSupportConversation(CustomerSupportDemo.factory(), model(), history,
                SupportKnowledge.demo(), budget);
        var key = new Key("customer-support", "shop", "alice", UUID.randomUUID().toString());
        history.create(key);
        var json = new ObjectMapper();
        System.out
            .println(json.writeValueAsString(support.answer(key, UUID.randomUUID(), "What is the refund window?")));
        support.answerStream(key, UUID.randomUUID(), "Does that apply to this purchase?")
            .doOnNext(event -> System.out.printf("event:%s\ndata:%s\n\n", event.event(),
                    json.writeValueAsString(event.data())))
            .blockLast(Duration.ofSeconds(10));
        var reopened = new JdbcConversationHistoryStore(dataSource);
        System.out.println(json.writeValueAsString(Map.of("conversationId", key.conversationId(), "persistedTurns",
                reopened.recent(key, 2).version().revision())));
    }

    private static ChatModel model() {
        return new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                return CustomerSupportDemo.text("Eligible purchases can be returned within 14 days [1].");
            }

            @Override
            public Flux<ChatResponse> stream(Prompt prompt) {
                return Flux.just(call(prompt));
            }
        };
    }

}
