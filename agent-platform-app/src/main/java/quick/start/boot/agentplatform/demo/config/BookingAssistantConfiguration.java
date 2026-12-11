package quick.start.boot.agentplatform.demo.config;

import java.time.Clock;
import java.time.Duration;
import java.util.UUID;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import quick.start.boot.agentplatform.demo.BookingAssistantService;
import quick.start.boot.agentplatform.sample.booking.AirlineGateway;
import quick.start.boot.agentplatform.sample.booking.BookingRunFlow;
import quick.start.boot.agentplatform.sample.booking.BookingAgentFactory;
import quick.start.boot.agentplatform.sample.booking.BookingService;
import quick.start.boot.agentplatform.sample.booking.BookingTask;
import quick.start.boot.agentplatform.sample.booking.JdbcAirlineSimulator;
import quick.start.boot.agentplatform.state.JdbcTaskRunStore;
import quick.start.boot.agentplatform.state.JdbcTaskStateStore;
import quick.start.boot.agentplatform.state.TaskRunStore;
import quick.start.boot.agentplatform.state.TaskKey;
import quick.start.boot.agentplatform.state.TaskStateStore;
import quick.start.boot.agentplatform.web.TaskOwnerResolver;
import quick.start.boot.agentplatform.web.TaskAccessAuthorizer;
import quick.start.boot.agentplatform.springai.AgentClientFactory;
import tools.jackson.databind.ObjectMapper;

/**
 * 配置本地预订样例。生产应用需接入自己的存储和身份解析。
 */
@Configuration(proxyBeanMethods = false)
public class BookingAssistantConfiguration {

    private static final TaskKey LOCAL_DEMO_OWNER = new TaskKey("demo-tenant", "local-demo-user", "booking-assistant");

    @Bean
    TaskOwnerResolver bookingTaskOwnerResolver() {
        // 固定主体仅供本地演示；生产应用必须从已验证的认证信息中解析主体。
        return ignored -> LOCAL_DEMO_OWNER;
    }

    @Bean
    TaskAccessAuthorizer bookingTaskAccessAuthorizer() {
        // 本地样例只允许固定的任务主体；生产应用应替换为现有授权服务或策略适配器。
        return TaskAccessAuthorizer.allowAll();
    }

    @Bean(name = "bookingDataSource", destroyMethod = "close")
    HikariDataSource bookingDataSource(@Value("${spring.datasource.url}") String url,
            @Value("${spring.datasource.username}") String username,
            @Value("${spring.datasource.password}") String password,
            @Value("${sample.booking.schema:agent_task}") String schema) {
        return database(url, username, password, schema, "task-state-schema.sql");
    }

    @Bean(name = "airlineDataSource", destroyMethod = "close")
    HikariDataSource airlineDataSource(@Value("${spring.datasource.url}") String url,
            @Value("${spring.datasource.username}") String username,
            @Value("${spring.datasource.password}") String password,
            @Value("${sample.airline.schema:booking_demo}") String schema) {
        return database(url, username, password, schema, "airline-schema.sql");
    }

    @Bean
    JdbcTemplate bookingJdbcTemplate(@Qualifier("bookingDataSource") DataSource dataSource) {
        return new JdbcTemplate(dataSource);
    }

    @Bean
    JdbcTemplate airlineJdbcTemplate(@Qualifier("airlineDataSource") DataSource dataSource) {
        return new JdbcTemplate(dataSource);
    }

    @Bean
    TaskStateStore<BookingTask> bookingTaskStateStore(JdbcTemplate bookingJdbcTemplate, ObjectMapper json) {
        return new JdbcTaskStateStore<>(bookingJdbcTemplate, json, BookingTask.class);
    }

    @Bean
    TaskRunStore<BookingRunFlow.State> bookingTaskRunStore(JdbcTemplate bookingJdbcTemplate, ObjectMapper json) {
        return new JdbcTaskRunStore<>(bookingJdbcTemplate, json, BookingRunFlow.State.class);
    }

    @Bean
    JdbcAirlineSimulator bookingAirlineGateway(JdbcTemplate airlineJdbcTemplate) {
        return new JdbcAirlineSimulator(airlineJdbcTemplate, Clock.systemUTC());
    }

    @Bean
    BookingService bookingService(TaskStateStore<BookingTask> bookingTaskStateStore,
            AirlineGateway bookingAirlineGateway) {
        return new BookingService(bookingTaskStateStore, bookingAirlineGateway, Clock.systemUTC());
    }

    @Bean
    BookingRunFlow bookingRunFlow(TaskRunStore<BookingRunFlow.State> bookingTaskRunStore) {
        return new BookingRunFlow(bookingTaskRunStore, "booking-" + UUID.randomUUID(), Duration.ofSeconds(30));
    }

    @Bean
    BookingAgentFactory bookingAgentFactory(ChatModel chatModel, @Qualifier("demoChatMemory") ChatMemory chatMemory,
            AgentClientFactory agentClientFactory) {
        return new BookingAgentFactory(chatModel, chatMemory, agentClientFactory);
    }

    @Bean
    BookingAssistantService bookingAssistantService(BookingService bookingService,
            TaskStateStore<BookingTask> bookingTaskStateStore, BookingRunFlow bookingRunFlow,
            BookingAgentFactory bookingAgentFactory) {
        var assistant = new BookingAssistantService(bookingService, bookingTaskStateStore, bookingRunFlow,
                bookingAgentFactory, Clock.systemUTC());
        assistant.initialize(LOCAL_DEMO_OWNER);
        return assistant;
    }

    private HikariDataSource database(String url, String username, String password, String schema, String resource) {
        var config = new HikariConfig();
        config.setJdbcUrl(url);
        config.setUsername(username);
        config.setPassword(password);
        config.setSchema(schema);
        config.setMaximumPoolSize(4);
        var source = new HikariDataSource(config);
        try {
            new ResourceDatabasePopulator(new ClassPathResource(resource)).execute(source);
            return source;
        }
        catch (RuntimeException failure) {
            source.close();
            throw failure;
        }
    }

}
