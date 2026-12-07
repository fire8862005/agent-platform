package quick.start.boot.agentplatform.sample.customersupport;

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

/** PostgreSQL 持久会话、多轮授权检索和公开 SSE 演示，无需模型服务。 */
public final class PersistentSupportDemo {

    private PersistentSupportDemo() {
    }

    public static void main(String[] args) throws Exception {
        var source = new DriverManagerDataSource(
                java.util.Objects.requireNonNull(System.getenv("AGENT_DB_URL"), "AGENT_DB_URL"),
                System.getenv("AGENT_DB_USERNAME"), System.getenv("AGENT_DB_PASSWORD"));
        var properties = new java.util.Properties();
        properties.setProperty("currentSchema", "support_conversation");
        source.setConnectionProperties(properties);
        execute(source);
    }

    static void execute(javax.sql.DataSource dataSource) {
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
