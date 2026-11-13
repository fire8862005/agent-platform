package quick.start.boot.agentplatform.sample.booking;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import tools.jackson.databind.ObjectMapper;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.messages.*;
import org.springframework.ai.chat.model.*;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.core.io.ClassPathResource;
import quick.start.boot.agentplatform.state.*;
import quick.start.boot.agentplatform.core.EvidenceTrace;
import quick.start.boot.agentplatform.springai.EvidenceToolCallback;
import quick.start.boot.agentplatform.springai.tool.GuardedToolCallback;
import static quick.start.boot.agentplatform.sample.booking.BookingServiceTest.*;
import static quick.start.boot.agentplatform.sample.booking.BookingTask.*;
import static org.assertj.core.api.Assertions.*;

class BookingAgentTest {

    @TempDir
    Path directory;

    @Test
    void runtimeUsesPersistentConstraintsAfterOneHundredTurnsAndRefreshesAfterToolCall() {
        var store = store();
        var purchases = new AtomicInteger();
        var gateway = new AirlineGateway() {
            public Offer offer(String id) {
                return OFFER;
            }

            public Receipt purchase(Purchase command) {
                purchases.incrementAndGet();
                return new Receipt(Status.SUCCEEDED, "order-1");
            }

            public Receipt lookup(String id) {
                return new Receipt(Status.SUCCEEDED, "order-1");
            }
        };
        var service = new BookingService(store, gateway, CLOCK);
        var initial = service.create(KEY, CONSTRAINTS);
        var quote = service.select(KEY, new Selection(initial.version(), OFFER.offerId()));
        service.confirm(KEY, quote.version());
        var toolRounds = new AtomicInteger();
        ChatModel model = prompt -> {
            assertThat(prompt.getContents()).contains("1800.00", "2030-02-01", "SHA", "PEK");
            var last = prompt.getInstructions()
                .stream()
                .filter(message -> !(message instanceof SystemMessage))
                .toList()
                .getLast();
            if (last instanceof ToolResponseMessage) {
                assertThat(prompt.getContents()).contains("BOOKED").doesNotContain("operationKey");
                toolRounds.incrementAndGet();
                return response(new AssistantMessage("Booked order-1"));
            }
            if (last.getText().equals("submit")) {
                assertThat(prompt.getContents()).doesNotContain("obsolete-constraint", "tenant-a", "user-a");
                return response(AssistantMessage.builder()
                    .content("")
                    .toolCalls(List.of(new AssistantMessage.ToolCall("call-1", "function", BookingTool.NAME, "{}")))
                    .build());
            }
            return response(new AssistantMessage("ok"));
        };
        var agent = new BookingAgent(new BookingAgent.Dependencies(KEY, store, service), model);
        agent.answer("conversation-1", "obsolete-constraint");
        for (int index = 0; index < 100; index++)
            agent.answer("conversation-1", "filler-" + index);
        var result = agent.answer("conversation-1", "submit");
        assertThat(result.answer()).isEqualTo("Booked order-1");
        assertThat(result.evidence()).hasSize(1);
        assertThat(purchases).hasValue(1);
        assertThat(toolRounds).hasValue(1);
        assertThat(agent.answer("new-conversation", "status").answer()).isEqualTo("ok");
    }

    @Test
    void modelCannotSupplyOwnerBudgetOrConfirmationAndStaleModelSnapshotCannotExecute() {
        var store = store();
        var service = new BookingService(store, BookingServiceTest.gateway(OFFER), CLOCK);
        var initial = service.create(KEY, CONSTRAINTS);
        var quote = service.select(KEY, new Selection(initial.version(), OFFER.offerId()));
        var confirmed = service.confirm(KEY, quote.version());
        var support = TaskAgentSupport.of(KEY, store, snapshot -> snapshot.state().phase().name());
        var tool = BookingTool.create(service, support);
        var patchTool = BookingPatchTool.create(service, support);
        var slot = new TaskStateSlot();
        var projected = new java.util.concurrent.atomic.AtomicReference<ToolContext>();
        ChatModel snapshotModel = new ChatModel() {
            public org.springframework.ai.model.tool.ToolCallingChatOptions getOptions() {
                return org.springframework.ai.model.tool.ToolCallingChatOptions.builder().build();
            }

            public ChatResponse call(org.springframework.ai.chat.prompt.Prompt prompt) {
                var options = (org.springframework.ai.model.tool.ToolCallingChatOptions) prompt.getOptions();
                projected.set(new ToolContext(options.getToolContext()));
                return response(new AssistantMessage("ok"));
            }
        };
        org.springframework.ai.chat.client.ChatClient.builder(snapshotModel)
            .defaultOptions(org.springframework.ai.model.tool.ToolCallingChatOptions.builder())
            .defaultAdvisors(new TaskStateAdvisor<>(() -> confirmed, snapshot -> "confirmed"))
            .build()
            .prompt()
            .user("view")
            .toolContext(support.toolContext(slot))
            .call()
            .content();
        var context = projected.get();
        assertThat(support.observedVersion(context)).isEqualTo(confirmed.version());
        for (String input : List.of("null", "[]", "{\"tenant\":\"other\"}", "{\"budget\":99999}", "{\"confirm\":true}",
                "{} {}")) {
            assertThatThrownBy(() -> tool.call(input, context)).isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> tool.call("{}")).isInstanceOf(RuntimeException.class);
        for (String input : List.of("{\"owner\":\"other\",\"maxTotalCny\":5000}",
                "{\"expectedVersion\":0,\"maxTotalCny\":5000}", "{\"tenant\":\"other\"}")) {
            assertThatThrownBy(() -> patchTool.call(input, context)).isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(store.load(KEY).state().constraints()).isEqualTo(CONSTRAINTS);
        service.amend(KEY, new Patch(confirmed.version(), TRIP.date().plusDays(1), null, null, null));
        assertThatThrownBy(() -> tool.call("{}", context))
            .isInstanceOf(org.springframework.dao.OptimisticLockingFailureException.class);
        assertThat(store.load(KEY).state().phase()).isEqualTo(Phase.DRAFT);
    }

    @Test
    void modelCanApplyReviewedConstraintPatchAndSeesThePersistedStateInTheNextRound() {
        var store = store();
        var service = new BookingService(store, BookingServiceTest.gateway(OFFER), CLOCK);
        service.create(KEY, CONSTRAINTS);
        var modelCalls = new AtomicInteger();
        ChatModel model = prompt -> {
            if (modelCalls.getAndIncrement() == 0) {
                assertThat(prompt.getContents()).contains("1800.00");
                return response(AssistantMessage.builder()
                    .content("")
                    .toolCalls(List.of(new AssistantMessage.ToolCall("patch-1", "function", BookingPatchTool.NAME,
                            "{\"maxTotalCny\":1500.00}")))
                    .build());
            }
            assertThat(prompt.getContents()).contains("1500.00").doesNotContain("1800.00");
            return response(new AssistantMessage("已按新预算更新订票条件。"));
        };
        var agent = new BookingAgent(new BookingAgent.Dependencies(KEY, store, service), model);

        var answer = agent.answer("conversation-patch", "把预算改成1500元");

        assertThat(answer.answer()).isEqualTo("已按新预算更新订票条件。");
        assertThat(store.load(KEY).state().constraints().maxTotalCny()).isEqualByComparingTo("1500.00");
        assertThat(store.load(KEY).version()).isEqualTo(1);
        assertThat(modelCalls).hasValue(2);
    }

    @Test
    void emptyConstraintPatchRequestsClarificationWithoutChangingTaskState() {
        var store = store();
        var service = new BookingService(store, BookingServiceTest.gateway(OFFER), CLOCK);
        var initial = service.create(KEY, CONSTRAINTS);
        var modelCalls = new AtomicInteger();
        ChatModel model = prompt -> {
            if (modelCalls.getAndIncrement() == 0)
                return response(AssistantMessage.builder()
                    .content("")
                    .toolCalls(List
                        .of(new AssistantMessage.ToolCall("patch-empty", "function", BookingPatchTool.NAME, "{}")))
                    .build());
            assertThat(prompt.getContents()).contains("1800.00");
            var toolResult = prompt.getInstructions()
                .stream()
                .filter(org.springframework.ai.chat.messages.ToolResponseMessage.class::isInstance)
                .map(org.springframework.ai.chat.messages.ToolResponseMessage.class::cast)
                .findFirst()
                .orElseThrow();
            assertThat(toolResult.getResponses().getFirst().responseData()).contains("clarification_required",
                    "请说明要调整的日期、出发地、目的地或总预算");
            return response(new AssistantMessage("请告诉我需要调整哪些订票条件。"));
        };
        var agent = new BookingAgent(new BookingAgent.Dependencies(KEY, store, service), model);

        var answer = agent.answer("conversation-clarify", "请改一下订票条件");

        assertThat(answer.answer()).isEqualTo("请告诉我需要调整哪些订票条件。");
        assertThat(store.load(KEY)).isEqualTo(initial);
        assertThat(modelCalls).hasValue(2);
    }

    @Test
    void resultProjectionHappensBeforeModelAndEvidenceReceiveTheResult() {
        ToolCallback raw = new ToolCallback() {
            public ToolDefinition getToolDefinition() {
                return ToolDefinition.builder().name("query").description("query").inputSchema("{}").build();
            }

            public String call(String input) {
                return "raw-secret:public-value";
            }
        };
        var guarded = new GuardedToolCallback(raw,
                new GuardedToolCallback.Policy(new GuardedToolCallback.Limits(100, 100), (input, context) -> {
                }, output -> output.substring(output.indexOf(':') + 1)));
        var trace = new EvidenceTrace();
        var evidence = new EvidenceToolCallback(guarded, trace, new ObjectMapper(), "execution");
        assertThat(evidence.call("{}")).isEqualTo("public-value");
        assertThat(trace.snapshot().toString()).contains("public-value").doesNotContain("raw-secret");
    }

    private TaskStateStore<BookingTask> store() {
        var source = new JdbcDataSource();
        source.setURL("jdbc:h2:file:" + directory.resolve("tasks").toAbsolutePath());
        new ResourceDatabasePopulator(new ClassPathResource("task-state-schema.sql")).execute(source);
        return new JdbcTaskStateStore<>(new JdbcTemplate(source), new ObjectMapper(), BookingTask.class);
    }

    private static ChatResponse response(AssistantMessage message) {
        return new ChatResponse(List.of(new Generation(message)));
    }

}
