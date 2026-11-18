package quick.start.boot.agentplatform.demo;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import quick.start.boot.agentplatform.sample.booking.AirlineGateway;
import quick.start.boot.agentplatform.sample.booking.BookingRunFlow;
import quick.start.boot.agentplatform.sample.booking.BookingAgentFactory;
import quick.start.boot.agentplatform.sample.booking.BookingService;
import quick.start.boot.agentplatform.sample.booking.BookingTask;
import quick.start.boot.agentplatform.springai.AgentStreamEvent;
import quick.start.boot.agentplatform.state.JdbcTaskRunStore;
import quick.start.boot.agentplatform.state.JdbcTaskStateStore;
import quick.start.boot.agentplatform.state.TaskRunStatus;
import quick.start.boot.agentplatform.state.TaskKey;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.assertThat;

class BookingAssistantServiceTest {

    private static final TaskKey OWNER = new TaskKey("demo-tenant", "booking-test-user", "booking-assistant");

    @TempDir
    Path directory;

    @Test
    void naturalLanguageTurnParksAgainAndPersistsOnlySafeTaskEvents() {
        var jdbc = database();
        var json = new ObjectMapper();
        var taskState = new JdbcTaskStateStore<>(jdbc, json, BookingTask.class);
        var runStore = new JdbcTaskRunStore<>(jdbc, json, BookingRunFlow.State.class);
        var clock = Clock.fixed(Instant.parse("2030-01-01T00:00:00Z"), ZoneOffset.UTC);
        var bookings = new BookingService(taskState, gateway(), clock);
        ChatModel model = new ChatModel() {
            @Override
            public ChatResponse call(org.springframework.ai.chat.prompt.Prompt request) {
                return new ChatResponse(List.of(new Generation(answerFor(request))));
            }

            @Override
            public reactor.core.publisher.Flux<ChatResponse> stream(org.springframework.ai.chat.prompt.Prompt request) {
                return reactor.core.publisher.Flux.just(new ChatResponse(List.of(new Generation(answerFor(request)))));
            }
        };
        var assistant = new BookingAssistantService(bookings, taskState, new BookingRunFlow(runStore),
                new BookingAgentFactory(model, MessageWindowChatMemory.builder().maxMessages(10).build()), clock);
        assistant.initialize(OWNER);

        var events = assistant.answer(OWNER, "conversation-1", "请把预算调整到 2200 元")
            .collectList()
            .block(Duration.ofSeconds(10));

        assertThat(events).extracting(Object::getClass)
            .contains(AgentStreamEvent.Start.class, AgentStreamEvent.Delta.class, AgentStreamEvent.Complete.class);
        assertThat(events).anySatisfy(event -> assertThat(event)
            .isInstanceOfSatisfying(AgentStreamEvent.InteractionRequested.class, interaction -> {
                assertThat(interaction.kind()).isEqualTo("CLARIFICATION");
                assertThat(interaction.interactionId()).startsWith("input-");
                assertThat(interaction.prompt()).contains("当前方案", "出发日期：2030-01-31", "行程：上海 → 北京", "总预算：¥2200.00",
                        "继续补充");
            }));
        var task = assistant.taskView(OWNER);
        assertThat(task.phase()).isEqualTo("DRAFT");
        assertThat(task.maxTotalCny()).isEqualTo("2200.00");
        assertThat(task.runStatus()).isEqualTo(TaskRunStatus.WAITING_FOR_INPUT.name());
        assertThat(assistant.eventsAfter(OWNER, 0, 100)).extracting("eventType")
            .contains("INPUT_RECEIVED", "TASK_STATE_UPDATED", "INPUT_REQUESTED");
        assertThat(assistant.eventsAfter(OWNER, 0, 100)).extracting("payload").doesNotContain("请把预算调整到 2200 元");
    }

    @Test
    void noChangeTurnShowsFinalPlanBeforeOfferingAnotherAdjustment() {
        var jdbc = database();
        var json = new ObjectMapper();
        var taskState = new JdbcTaskStateStore<>(jdbc, json, BookingTask.class);
        var runStore = new JdbcTaskRunStore<>(jdbc, json, BookingRunFlow.State.class);
        var clock = Clock.fixed(Instant.parse("2030-01-01T00:00:00Z"), ZoneOffset.UTC);
        var bookings = new BookingService(taskState, gateway(), clock);
        ChatModel model = new ChatModel() {
            @Override
            public ChatResponse call(org.springframework.ai.chat.prompt.Prompt request) {
                return new ChatResponse(List.of(new Generation(new AssistantMessage("好的，当前方案无需修改。"))));
            }

            @Override
            public reactor.core.publisher.Flux<ChatResponse> stream(org.springframework.ai.chat.prompt.Prompt request) {
                return reactor.core.publisher.Flux.just(call(request));
            }
        };
        var assistant = new BookingAssistantService(bookings, taskState, new BookingRunFlow(runStore),
                new BookingAgentFactory(model, MessageWindowChatMemory.builder().maxMessages(10).build()), clock);
        assistant.initialize(OWNER);

        var events = assistant.answer(OWNER, "conversation-no-change", "不需要修改了")
            .collectList()
            .block(Duration.ofSeconds(10));

        assertThat(events).anySatisfy(event -> assertThat(event)
            .isInstanceOfSatisfying(AgentStreamEvent.InteractionRequested.class, interaction -> {
                assertThat(interaction.prompt()).contains("当前方案（最终版）", "出发日期：2030-01-31", "行程：上海 → 北京", "总预算：¥1800.00",
                        "继续补充或调整条件");
                assertThat(interaction.prompt().indexOf("当前方案（最终版）"))
                    .isLessThan(interaction.prompt().indexOf("如果方案符合预期"));
            }));
    }

    @Test
    void incompleteBudgetTurnUsesFieldClarificationFromTheSseServiceEntryPoint() {
        var jdbc = database();
        var json = new ObjectMapper();
        var taskState = new JdbcTaskStateStore<>(jdbc, json, BookingTask.class);
        var runStore = new JdbcTaskRunStore<>(jdbc, json, BookingRunFlow.State.class);
        var clock = Clock.fixed(Instant.parse("2030-01-01T00:00:00Z"), ZoneOffset.UTC);
        var bookings = new BookingService(taskState, gateway(), clock);
        ChatModel model = new ChatModel() {
            @Override
            public ChatResponse call(org.springframework.ai.chat.prompt.Prompt request) {
                return new ChatResponse(List.of(new Generation(answerForMissingBudget(request))));
            }

            @Override
            public reactor.core.publisher.Flux<ChatResponse> stream(org.springframework.ai.chat.prompt.Prompt request) {
                return reactor.core.publisher.Flux.just(call(request));
            }
        };
        var assistant = new BookingAssistantService(bookings, taskState, new BookingRunFlow(runStore),
                new BookingAgentFactory(model, MessageWindowChatMemory.builder().maxMessages(10).build()), clock);
        assistant.initialize(OWNER);

        var events = assistant.answer(OWNER, "conversation-missing-budget", "预算要换")
            .collectList()
            .block(Duration.ofSeconds(10));

        assertThat(events).anySatisfy(event -> assertThat(event).isInstanceOfSatisfying(AgentStreamEvent.Delta.class,
                delta -> assertThat(delta.text()).contains("预算尚未变更", "新的金额").doesNotContain("目的地")));
        assertThat(events)
            .anySatisfy(event -> assertThat(event).isInstanceOfSatisfying(AgentStreamEvent.InteractionRequested.class,
                    interaction -> assertThat(interaction.prompt()).contains("当前方案（最终版）", "总预算：¥1800.00")));
        assertThat(assistant.taskView(OWNER).maxTotalCny()).isEqualTo("1800.00");
    }

    private JdbcTemplate database() {
        var source = new JdbcDataSource();
        source.setURL("jdbc:h2:file:" + directory.resolve("tasks").toAbsolutePath());
        new ResourceDatabasePopulator(new ClassPathResource("task-state-schema.sql")).execute(source);
        return new JdbcTemplate(source);
    }

    private AirlineGateway gateway() {
        return new AirlineGateway() {
            @Override
            public BookingTask.Offer offer(String offerId) {
                throw new UnsupportedOperationException();
            }

            @Override
            public Receipt purchase(Purchase command) {
                return Receipt.unknown();
            }

            @Override
            public Receipt lookup(String operationKey) {
                return Receipt.unknown();
            }
        };
    }

    private static AssistantMessage answerFor(org.springframework.ai.chat.prompt.Prompt request) {
        boolean toolReturned = request.getInstructions().stream().anyMatch(ToolResponseMessage.class::isInstance);
        if (toolReturned)
            return new AssistantMessage("已将预算调整到 2200 元。");
        return AssistantMessage.builder()
            .content("")
            .toolCalls(List.of(new AssistantMessage.ToolCall("patch-1", "function", "amend_booking_constraints",
                    "{\"maxTotalCny\":{\"status\":\"PROVIDED\",\"value\":\"2200.00\",\"evidence\":\"预算调整到 2200 元\"}}")))
            .build();
    }

    private static AssistantMessage answerForMissingBudget(org.springframework.ai.chat.prompt.Prompt request) {
        boolean toolReturned = request.getInstructions().stream().anyMatch(ToolResponseMessage.class::isInstance);
        if (toolReturned)
            return new AssistantMessage("预算尚未变更，请提供新的金额。");
        return AssistantMessage.builder()
            .content("")
            .toolCalls(List.of(new AssistantMessage.ToolCall("missing-budget", "function", "amend_booking_constraints",
                    "{\"maxTotalCny\":{\"status\":\"MISSING\",\"evidence\":\"预算要换\"}}")))
            .build();
    }

}
