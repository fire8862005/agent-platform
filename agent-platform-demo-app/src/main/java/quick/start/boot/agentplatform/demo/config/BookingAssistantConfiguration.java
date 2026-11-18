package quick.start.boot.agentplatform.demo.config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Locale;
import org.h2.jdbcx.JdbcDataSource;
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
 * Local booking sample wiring; production applications provide their own storage and
 * identity.
 */
@Configuration(proxyBeanMethods = false)
public class BookingAssistantConfiguration {

    private static final TaskKey LOCAL_DEMO_OWNER = new TaskKey("demo-tenant", "local-demo-user", "booking-assistant");

    @Bean
    TaskOwnerResolver bookingTaskOwnerResolver() {
        // This fixed principal is for the local sample only; production apps must resolve
        // verified auth claims.
        return ignored -> LOCAL_DEMO_OWNER;
    }

    @Bean
    TaskAccessAuthorizer bookingTaskAccessAuthorizer() {
        // The local sample has one fixed owner. Production apps replace this
        // bean with their existing authorization service or policy adapter.
        return TaskAccessAuthorizer.allowAll();
    }

    @Bean(name = "bookingDataSource")
    JdbcDataSource bookingDataSource() throws IOException {
        Path file = safeDatabaseFile(Path.of("target", "booking-assistant"), "tasks");
        return database(file, "task-state-schema.sql");
    }

    @Bean(name = "airlineDataSource")
    JdbcDataSource airlineDataSource() throws IOException {
        Path file = safeDatabaseFile(Path.of("target", "booking-assistant"), "airline");
        return database(file, "airline-schema.sql");
    }

    @Bean
    JdbcTemplate bookingJdbcTemplate(@Qualifier("bookingDataSource") JdbcDataSource dataSource) {
        return new JdbcTemplate(dataSource);
    }

    @Bean
    JdbcTemplate airlineJdbcTemplate(@Qualifier("airlineDataSource") JdbcDataSource dataSource) {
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
        return new BookingRunFlow(bookingTaskRunStore);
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

    private JdbcDataSource database(Path file, String schema) throws IOException {
        Files.createDirectories(file.getParent());
        var source = new JdbcDataSource();
        source.setURL("jdbc:h2:file:" + file.toString().replace('\\', '/'));
        new ResourceDatabasePopulator(new ClassPathResource(schema)).execute(source);
        return source;
    }

    static Path safeDatabaseFile(Path dataDirectory, String fileName) throws IOException {
        Path candidate = dataDirectory.resolve(fileName).toAbsolutePath().normalize();
        Path ancestor = candidate;
        while (ancestor != null && !Files.exists(ancestor))
            ancestor = ancestor.getParent();
        if (ancestor == null)
            throw new IllegalStateException("cannot resolve booking database directory");
        Path resolved = ancestor.toRealPath().resolve(ancestor.relativize(candidate)).normalize();
        List<String> protectedRoots = List.of("d:/code/ai/lianghua/runtime_data/warehouse",
                "d:/code/ai/lianghua/runtime_data/warehouse_reconstructed");
        String checked = resolved.toString().replace('\\', '/').toLowerCase(Locale.ROOT);
        boolean protectedTarget = protectedRoots.stream()
            .anyMatch(root -> checked.equals(root) || checked.startsWith(root + "/"));
        if (protectedTarget)
            throw new IllegalStateException("booking database path is outside the demo output workspace");
        return resolved;
    }

}
