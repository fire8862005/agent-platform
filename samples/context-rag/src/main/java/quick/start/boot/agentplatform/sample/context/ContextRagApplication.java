package quick.start.boot.agentplatform.sample.context;

import java.util.List;
import java.util.Locale;
import tools.jackson.databind.ObjectMapper;
import io.micrometer.observation.ObservationRegistry;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.chat.memory.repository.jdbc.JdbcChatMemoryRepository;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tokenizer.JTokkitTokenCountEstimator;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;
import quick.start.boot.agentplatform.springai.*;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import quick.start.boot.agentplatform.springai.context.*;

/** 独立运行的教学样例；不会被 demo-app 的组件扫描加载。 */
@SpringBootApplication
public class ContextRagApplication {

    private static final KnowledgeIndex.Scope SCOPE = new KnowledgeIndex.Scope("sample-tenant", "v1");

    private static final int OUTPUT_TOKENS = 1024;

    public static void main(String[] args) {
        // 这是一次性命令行应用；显式退出，避免模型 Advisor 的非守护线程阻止进程结束。
        System.exit(SpringApplication.exit(SpringApplication.run(ContextRagApplication.class, args)));
    }

    @Bean
    CommandLineRunner sample(Environment environment, ChatModel model, EmbeddingModel embeddings, ObjectMapper json) {
        return args -> {
            String question = environment.getProperty("sample.question", "退款什么时候到账？");
            Mode mode = Mode.valueOf(environment.getProperty("sample.mode", "HELP").toUpperCase(Locale.ROOT));
            switch (mode) {
                case HELP ->
                    System.out.println("使用 --sample.mode=memory|rag|handoff|stage|publish|search；RAG 导入与发布参数见 README。");
                case MEMORY -> System.out.println(answerWithMemory(client(model), environment, question));
                case HANDOFF -> System.out.println(handoff(client(model), knowledge(embeddings), json, question));
                case STAGE -> new KnowledgeCommands(environment, embeddings, json).stage();
                case PUBLISH -> new KnowledgeCommands(environment, embeddings, json).publish();
                case RAG, SEARCH -> {
                    var knowledge = new KnowledgeCommands(environment, embeddings, json);
                    var hits = knowledge.library().retrieve(knowledge.reader(), question);
                    Object result = mode == Mode.SEARCH ? RagAnswerService.citations(hits)
                            : new RagAnswerService(client(model)).answer(question, hits);
                    System.out.println(json.writeValueAsString(result));
                }
            }
        };
    }

    private ChatClient client(ChatModel model) {
        return ChatClient.builder(model)
            .defaultOptions(ToolCallingChatOptions.builder().maxTokens(OUTPUT_TOKENS))
            .defaultAdvisors(ToolCallingAdvisor.builder().build(),
                    new ContextBudgetAdvisor(new ContextBudget(8192, OUTPUT_TOKENS, 1024),
                            new TextPromptTokenEstimator(new JTokkitTokenCountEstimator())))
            .build();
    }

    private String answerWithMemory(ChatClient client, Environment environment, String question) {
        var config = new HikariConfig();
        config.setJdbcUrl(environment.getRequiredProperty("spring.datasource.url"));
        config.setUsername(environment.getRequiredProperty("spring.datasource.username"));
        config.setPassword(environment.getRequiredProperty("spring.datasource.password"));
        config.setSchema(environment.getProperty("sample.memory.schema", "context_memory"));
        config.setMaximumPoolSize(2);
        try (var source = new HikariDataSource(config)) {
            new ResourceDatabasePopulator(new ClassPathResource("sample-schema.sql")).execute(source);
            var transactions = new TransactionTemplate(new DataSourceTransactionManager(source));
            var conversation = new PersistentConversation(client,
                    JdbcChatMemoryRepository.builder().dataSource(source).build(),
                    new PersistentConversation.Storage(new JdbcTemplate(source), transactions));
            return conversation.answer(new ConversationKey(SCOPE.tenant(), "sample-user", "learning"), question);
        }
    }

    private KnowledgeIndex knowledge(EmbeddingModel embeddings) {
        return new KnowledgeIndex(embeddings,
                List.of(new KnowledgeIndex.Source(SCOPE, "memory-guide",
                        "会话 memory 应区分租户、用户、会话。成功后原子保存完整轮次，并发更新用 revision 检查。"),
                        new KnowledgeIndex.Source(SCOPE, "rag-guide",
                                "RAG 先切片、生成 embedding，再按范围和版本进行向量检索。回答同时返回实际命中的 chunkId 与来源版本。检索命中不等于模型结论正确。")));
    }

    private String handoff(ChatClient client, KnowledgeIndex index, ObjectMapper json, String question)
            throws java.io.IOException {
        var references = index.retrieve(question, SCOPE)
            .stream()
            .map(document -> new ResearchHandoff.Reference(document.getId(), document.getText()))
            .toList();
        if (references.isEmpty())
            return "未找到当前知识范围内的参考资料。";
        var tool = new ResearchHandoff(json, new ResearchHandoff.Brief(question, references));
        var properties = new AgentProperties(10_000, 32_000, "", java.time.Duration.ofMinutes(2),
                java.time.Duration.ofSeconds(60), java.time.Duration.ofSeconds(10));
        var executor = new AgentRequestExecutor(request -> List.of(), json, properties, ObservationRegistry.NOOP);
        var factory = new AgentClientFactory(executor, properties);
        var registry = new InMemoryAgentRegistry();
        registry
            .register(factory.builder("coordinator", client.mutate()).toolResolver(request -> List.of(tool)).build());
        registry.register(factory.builder(ResearchHandoff.TARGET, client.mutate()).build());
        var runtime = new AgentRuntime(registry, properties);
        return runtime
            .chatResponse(
                    AgentRequest.builder("先调用 research_brief，再根据其结构化结果回答：" + question).agentId("coordinator").build())
            .chatResponse()
            .getResult()
            .getOutput()
            .getText();
    }

    private enum Mode {

        HELP, MEMORY, RAG, HANDOFF, STAGE, PUBLISH, SEARCH

    }

}
