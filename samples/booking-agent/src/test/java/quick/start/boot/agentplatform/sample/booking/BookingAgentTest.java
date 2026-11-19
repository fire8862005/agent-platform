package quick.start.boot.agentplatform.sample.booking;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.Optional;
import tools.jackson.databind.ObjectMapper;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.messages.*;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.ai.chat.model.*;
import reactor.core.publisher.Flux;
import java.time.Duration;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.core.io.ClassPathResource;
import quick.start.boot.agentplatform.state.*;
import quick.start.boot.agentplatform.core.EvidenceTrace;
import quick.start.boot.agentplatform.springai.EvidenceToolCallback;
import quick.start.boot.agentplatform.springai.AgentStreamEvent;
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
        var agent = new BookingAgent(new BookingAgent.Dependencies(store, service), model);
        agent.answer(KEY, "conversation-1", "obsolete-constraint");
        for (int index = 0; index < 100; index++)
            agent.answer(KEY, "conversation-1", "filler-" + index);
        var result = agent.answer(KEY, "conversation-1", "submit");
        assertThat(result.answer()).isEqualTo("Booked order-1");
        assertThat(result.evidence()).hasSize(1);
        assertThat(purchases).hasValue(1);
        assertThat(toolRounds).hasValue(1);
        assertThat(agent.answer(KEY, "new-conversation", "status").answer()).isEqualTo("ok");
    }

    @Test
    void forgedToolArgumentsAndStaleTaskSnapshotCannotSubmitBooking() {
        var store = store();
        var purchases = new AtomicInteger();
        var service = new BookingService(store, new AirlineGateway() {
            public Offer offer(String id) {
                return OFFER;
            }

            public Receipt purchase(Purchase command) {
                purchases.incrementAndGet();
                return new Receipt(Status.SUCCEEDED, "order-1");
            }

            public Receipt lookup(String id) {
                return Receipt.unknown();
            }
        }, CLOCK);
        var created = service.create(KEY, CONSTRAINTS);
        var selected = service.select(KEY, new Selection(created.version(), OFFER.offerId()));
        var confirmed = service.confirm(KEY, selected.version());
        long confirmedVersion = confirmed.version();
        TaskKey otherOwner = new TaskKey("tenant-b", "user-b", "booking-b");
        var otherInitial = service.create(otherOwner,
                new Constraints(new Trip(TRIP.date().plusDays(2), "CAN", "LAX"), new java.math.BigDecimal("2400.00")));
        var modelCalls = new AtomicInteger();
        ChatModel model = prompt -> {
            int call = modelCalls.getAndIncrement();
            if (call == 0) {
                return response(AssistantMessage.builder()
                    .content("")
                    .toolCalls(List.of(new AssistantMessage.ToolCall("forged", "function", BookingTool.NAME,
                            "{\"owner\":\"tenant-b/user-b/booking-b\"}")))
                    .build());
            }
            service.amend(KEY, new Patch(confirmedVersion, TRIP.date().plusDays(1), null, null, null));
            return response(AssistantMessage.builder()
                .content("")
                .toolCalls(List.of(new AssistantMessage.ToolCall("stale", "function", BookingTool.NAME, "{}")))
                .build());
        };
        var agent = new BookingAgent(new BookingAgent.Dependencies(store, service), model);

        assertThatThrownBy(() -> agent.answer(KEY, "forged", "submit")).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> agent.answer(KEY, "stale", "submit")).isInstanceOf(RuntimeException.class);

        assertThat(purchases).hasValue(0);
        assertThat(store.load(otherOwner).state().constraints()).isEqualTo(
                new Constraints(new Trip(TRIP.date().plusDays(2), "CAN", "LAX"), new java.math.BigDecimal("2400.00")));
        assertThat(store.load(KEY).version()).isEqualTo(confirmedVersion + 1);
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
                            "{\"maxTotalCny\":{\"status\":\"PROVIDED\",\"value\":\"1500.00\",\"evidence\":\"预算改成1500元\"}}")))
                    .build());
            }
            assertThat(prompt.getContents()).contains("1500.00").doesNotContain("1800.00");
            return response(new AssistantMessage("已按新预算更新订票条件。"));
        };
        var agent = new BookingAgent(new BookingAgent.Dependencies(store, service), model);

        var answer = agent.answer(KEY, "conversation-patch", "把预算改成1500元");

        assertThat(answer.answer()).isEqualTo("已按新预算更新订票条件。");
        assertThat(store.load(KEY).state().constraints().maxTotalCny()).isEqualByComparingTo("1500.00");
        assertThat(store.load(KEY).version()).isEqualTo(1);
        assertThat(modelCalls).hasValue(2);
    }

    @Test
    void configuredFieldNormalizerCanApplyRelativeDatePatch() {
        var store = store();
        var relativeDateClock = Clock.fixed(Instant.parse("2030-01-01T12:00:00Z"), ZoneId.of("UTC"));
        Map<String, Function<TaskStatePatchProposalValidator.FieldInput, Optional<String>>> normalizers = Map.of("date",
                input -> input.value().equals("下周五")
                        ? Optional.of(LocalDate.now(relativeDateClock).plusDays(10).toString()) : Optional.empty());
        var service = new BookingService(store, BookingServiceTest.gateway(OFFER), relativeDateClock, normalizers);
        service.create(KEY, CONSTRAINTS);
        var modelCalls = new AtomicInteger();
        ChatModel model = prompt -> {
            var system = prompt.getInstructions()
                .stream()
                .filter(SystemMessage.class::isInstance)
                .map(Message::getText)
                .reduce("", (left, right) -> left + right);
            assertThat(system).contains("日期 value 必须逐字摘录", "不得自行推断、计算或改写", "只有返回 applied")
                .doesNotContain("当前日期：", "时区：", "下周五=2030-01-11");
            if (modelCalls.getAndIncrement() == 0)
                return response(AssistantMessage.builder()
                    .content("")
                    .toolCalls(List.of(new AssistantMessage.ToolCall("patch-relative", "function",
                            BookingPatchTool.NAME,
                            "{\"date\":{\"status\":\"PROVIDED\",\"value\":\"下周五\",\"evidence\":\"出发日期改到下周五\"},\"maxTotalCny\":{\"status\":\"PROVIDED\",\"value\":\"2200.00\",\"evidence\":\"预算提高到 2200 元\"}}")))
                    .build());
            assertThat(prompt.getContents()).contains("2030-01-11", "2200.00");
            return response(new AssistantMessage("已改到下周五，预算提高到 2200 元。"));
        };
        var agent = new BookingAgent(new BookingAgent.Dependencies(store, service), model,
                MessageWindowChatMemory.builder().maxMessages(10).build());

        var answer = agent.answer(KEY, "conversation-relative-date", "把出发日期改到下周五，预算提高到 2200 元。");

        assertThat(answer.answer()).isEqualTo("已改到下周五，预算提高到 2200 元。");
        assertThat(store.load(KEY).state().constraints().trip().date()).isEqualTo(java.time.LocalDate.of(2030, 1, 11));
        assertThat(store.load(KEY).state().constraints().maxTotalCny()).isEqualByComparingTo("2200.00");
        assertThat(modelCalls).hasValue(2);
    }

    @Test
    void defaultDateHandlingClarifiesNaturalLanguageAndLeavesTheTaskUnchanged() {
        var store = store();
        var relativeDateClock = Clock.fixed(Instant.parse("2030-01-01T12:00:00Z"), ZoneId.of("UTC"));
        var service = new BookingService(store, BookingServiceTest.gateway(OFFER), relativeDateClock);
        var initial = service.create(KEY, CONSTRAINTS);
        var modelCalls = new AtomicInteger();
        ChatModel model = prompt -> {
            if (modelCalls.getAndIncrement() == 0)
                return response(AssistantMessage.builder()
                    .content("")
                    .toolCalls(List.of(new AssistantMessage.ToolCall("relative-date", "function", BookingPatchTool.NAME,
                            "{\"date\":{\"status\":\"PROVIDED\",\"value\":\"下周五\",\"evidence\":\"出发日期改到下周五\"}}")))
                    .build());
            var toolResponse = prompt.getInstructions()
                .stream()
                .filter(ToolResponseMessage.class::isInstance)
                .map(ToolResponseMessage.class::cast)
                .flatMap(message -> message.getResponses().stream())
                .map(ToolResponseMessage.ToolResponse::responseData)
                .reduce("", (left, right) -> left + right);
            assertThat(toolResponse).contains("无法从原话解析出发日期", "请提供明确日期（格式：YYYY-MM-DD）");
            return response(new AssistantMessage("‘下周五’无法可靠转换为具体日期，出发日期尚未修改。请按 YYYY-MM-DD 格式提供明确日期。"));
        };
        var agent = new BookingAgent(new BookingAgent.Dependencies(store, service), model,
                MessageWindowChatMemory.builder().maxMessages(10).build());

        var answer = agent.answer(KEY, "conversation-date-clarification", "把出发日期改到下周五");

        assertThat(answer.answer()).contains("尚未修改", "YYYY-MM-DD");
        assertThat(store.load(KEY)).isEqualTo(initial);
        assertThat(modelCalls).hasValue(2);
    }

    @Test
    void relativeDateIsPassedUnmodifiedWithoutPromptingModelToInterpretIt() {
        var store = store();
        var service = new BookingService(store, BookingServiceTest.gateway(OFFER), CLOCK);
        service.create(KEY, CONSTRAINTS);
        ChatModel model = prompt -> {
            var userText = prompt.getInstructions()
                .stream()
                .filter(UserMessage.class::isInstance)
                .map(Message::getText)
                .reduce("", (left, right) -> left + right);
            assertThat(userText).contains("下周五").doesNotContain("2026-02-06");
            var system = prompt.getInstructions()
                .stream()
                .filter(SystemMessage.class::isInstance)
                .map(Message::getText)
                .reduce("", (left, right) -> left + right);
            assertThat(system).contains("日期 value 必须逐字摘录", "不得自行推断、计算或改写").doesNotContain("当前日期：", "时区：", "下周五=");
            return response(new AssistantMessage("请继续确认日期。"));
        };
        var agent = new BookingAgent(new BookingAgent.Dependencies(store, service), model,
                MessageWindowChatMemory.builder().maxMessages(10).build());

        assertThat(agent.answer(KEY, "conversation-relative-date-hint", "把出发日期改到下周五").answer()).isEqualTo("请继续确认日期。");
    }

    @Test
    void modelSubmitsMissingDestinationAndReceivesBusinessClarification() {
        var store = store();
        var service = new BookingService(store, BookingServiceTest.gateway(OFFER), CLOCK);
        var initial = service.create(KEY, CONSTRAINTS);
        var calls = new AtomicInteger();
        ChatModel model = prompt -> {
            if (calls.getAndIncrement() == 0)
                return response(
                        AssistantMessage.builder()
                            .content("")
                            .toolCalls(List.of(new AssistantMessage.ToolCall("missing-destination", "function",
                                    BookingPatchTool.NAME,
                                    "{\"destination\":{\"status\":\"MISSING\",\"evidence\":\"目的地换了\"}}")))
                            .build());
            return response(new AssistantMessage("目的地尚未变更，请提供新的城市或机场。"));
        };
        var agent = new BookingAgent(new BookingAgent.Dependencies(store, service), model);

        var answer = agent.answer(KEY, "conversation-missing-destination", "我说目的地换了");

        assertThat(answer.answer()).contains("目的地尚未变更", "新的城市或机场");
        assertThat(store.load(KEY)).isEqualTo(initial);
        assertThat(calls).hasValue(2);
    }

    @Test
    void modelSubmitsMissingBudgetAndDoesNotAskForAnUnrelatedField() {
        var store = store();
        var service = new BookingService(store, BookingServiceTest.gateway(OFFER), CLOCK);
        var initial = service.create(KEY, CONSTRAINTS);
        var calls = new AtomicInteger();
        ChatModel model = prompt -> {
            if (calls.getAndIncrement() == 0)
                return response(AssistantMessage.builder()
                    .content("")
                    .toolCalls(List.of(new AssistantMessage.ToolCall("missing-budget", "function",
                            BookingPatchTool.NAME, "{\"maxTotalCny\":{\"status\":\"MISSING\",\"evidence\":\"预算要换\"}}")))
                    .build());
            return response(new AssistantMessage("预算尚未变更，请提供具体金额。"));
        };
        var agent = new BookingAgent(new BookingAgent.Dependencies(store, service), model);

        var answer = agent.answer(KEY, "conversation-missing-budget", "预算要换");

        assertThat(answer.answer()).contains("预算尚未变更", "具体金额").doesNotContain("目的地");
        assertThat(store.load(KEY)).isEqualTo(initial);
    }

    @Test
    void structuredProposalWithAmbiguousFieldsClarifiesAllFieldsTogether() {
        var store = store();
        var service = new BookingService(store, BookingServiceTest.gateway(OFFER), CLOCK);
        var initial = service.create(KEY, CONSTRAINTS);
        var calls = new AtomicInteger();
        ChatModel model = prompt -> {
            if (calls.getAndIncrement() == 0)
                return response(AssistantMessage.builder()
                    .content("")
                    .toolCalls(List.of(new AssistantMessage.ToolCall("ambiguous", "function", BookingPatchTool.NAME,
                            "{\"date\":{\"status\":\"AMBIGUOUS\",\"evidence\":\"日期和目的地\"},\"destination\":{\"status\":\"AMBIGUOUS\",\"evidence\":\"日期和目的地\"}}")))
                    .build());
            return response(new AssistantMessage("请分别确认日期和目的地。"));
        };
        var agent = new BookingAgent(new BookingAgent.Dependencies(store, service), model);

        var answer = agent.answer(KEY, "conversation-ambiguous", "日期和目的地都不确定");

        assertThat(answer.answer()).contains("日期", "目的地");
        assertThat(store.load(KEY)).isEqualTo(initial);
    }

    @Test
    void requestValidationStillRunsBeforeTheModel() {
        var store = store();
        var service = new BookingService(store, BookingServiceTest.gateway(OFFER), CLOCK);
        ChatModel model = prompt -> {
            throw new AssertionError("model must not be called for invalid request");
        };
        var agent = new BookingAgent(new BookingAgent.Dependencies(store, service), model);

        assertThatThrownBy(() -> agent.answer(KEY, " ", "预算要换")).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("conversationId");
        assertThatThrownBy(() -> agent.answer(KEY, "conversation-too-long", "预算要换" + "x".repeat(2000)))
            .isInstanceOf(quick.start.boot.agentplatform.springai.AgentRequestValidationException.class);
        assertThatThrownBy(() -> agent.answerStream(KEY, " ", "预算要换")).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("conversationId");
    }

    @Test
    void missingConversationIdUsesTheOwnerScopedDefaultMemoryForSyncAndStreamCalls() {
        var store = store();
        var service = new BookingService(store, BookingServiceTest.gateway(OFFER), CLOCK);
        service.create(KEY, CONSTRAINTS);
        var prompts = new CopyOnWriteArrayList<String>();
        ChatModel model = new ChatModel() {
            @Override
            public ChatResponse call(org.springframework.ai.chat.prompt.Prompt prompt) {
                prompts.add(prompt.getContents());
                return response(new AssistantMessage("ok"));
            }

            @Override
            public Flux<ChatResponse> stream(org.springframework.ai.chat.prompt.Prompt prompt) {
                prompts.add(prompt.getContents());
                return Flux.just(response(new AssistantMessage("stream answer")));
            }
        };
        var agent = new BookingAgent(new BookingAgent.Dependencies(store, service), model);

        agent.answer(KEY, "default conversation first turn");
        agent.answer(KEY, null, "default conversation second turn");
        var events = agent.answerStream(KEY, "default conversation stream turn")
            .collectList()
            .block(Duration.ofSeconds(5));

        assertThat(prompts).hasSize(3);
        assertThat(prompts.get(1)).contains("default conversation first turn", "default conversation second turn");
        assertThat(prompts.get(2)).contains("default conversation first turn", "default conversation second turn",
                "default conversation stream turn");
        assertThat(events).extracting(Object::getClass)
            .containsExactly(AgentStreamEvent.Start.class, AgentStreamEvent.Delta.class,
                    AgentStreamEvent.Complete.class);
    }

    @Test
    void bookingAgentStreamsNaturalLanguageAnswerEvents() {
        var store = store();
        var service = new BookingService(store, BookingServiceTest.gateway(OFFER), CLOCK);
        service.create(KEY, CONSTRAINTS);
        ChatModel model = new ChatModel() {
            @Override
            public ChatResponse call(org.springframework.ai.chat.prompt.Prompt prompt) {
                return response(new AssistantMessage("流式回答"));
            }

            @Override
            public Flux<ChatResponse> stream(org.springframework.ai.chat.prompt.Prompt prompt) {
                return Flux.just(response(new AssistantMessage("流式回答")));
            }
        };
        var agent = new BookingAgent(new BookingAgent.Dependencies(store, service), model);

        var events = agent.answerStream(KEY, "conversation-stream", "请总结当前订票任务")
            .collectList()
            .block(Duration.ofSeconds(5));
        assertThat(events).extracting(Object::getClass)
            .containsExactly(AgentStreamEvent.Start.class, AgentStreamEvent.Delta.class,
                    AgentStreamEvent.Complete.class);
        assertThat(((AgentStreamEvent.Delta) events.get(1)).text()).isEqualTo("流式回答");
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

    @Test
    void oneSharedAgentKeepsOwnerStateAndMemoryIsolated() {
        var store = store();
        var service = new BookingService(store, BookingServiceTest.gateway(OFFER), CLOCK);
        service.create(KEY, CONSTRAINTS);
        TaskKey otherOwner = new TaskKey("tenant-b", "user-b", "booking-b");
        service.create(otherOwner,
                new Constraints(new Trip(TRIP.date().plusDays(2), "CAN", "LAX"), new java.math.BigDecimal("2400.00")));
        var seenPrompts = new CopyOnWriteArrayList<String>();
        ChatModel model = prompt -> {
            seenPrompts.add(prompt.getContents());
            if (seenPrompts.size() == 2)
                assertThat(prompt.getContents()).doesNotContain("owner-a-secret").contains("owner-b-message");
            return response(new AssistantMessage("ok"));
        };
        var factory = new BookingAgentFactory(model, MessageWindowChatMemory.builder().maxMessages(10).build());
        var shared = factory.create(store, service);

        assertThat(shared.answer(KEY, "owner-a-secret").answer()).isEqualTo("ok");
        assertThat(shared.answer(otherOwner, "owner-b-message").answer()).isEqualTo("ok");
        assertThat(seenPrompts).hasSize(2);
        assertThat(seenPrompts.get(0)).contains("1800.00", "SHA", "PEK");
        assertThat(seenPrompts.get(1)).contains("2400.00", "CAN", "LAX");
    }

    @Test
    void oneSharedAgentKeepsConcurrentOwnerStateAndDefaultMemoryIsolated() throws Exception {
        var store = store();
        var service = new BookingService(store, BookingServiceTest.gateway(OFFER), CLOCK);
        service.create(KEY, CONSTRAINTS);
        TaskKey otherOwner = new TaskKey("tenant-b", "user-b", "booking-b");
        service.create(otherOwner,
                new Constraints(new Trip(TRIP.date().plusDays(2), "CAN", "LAX"), new java.math.BigDecimal("2400.00")));
        var enteredModel = new CountDownLatch(2);
        var releaseModel = new CountDownLatch(1);
        ChatModel model = prompt -> {
            String contents = prompt.getContents();
            if (contents.contains("concurrent-owner-a"))
                assertThat(contents).contains("1800.00", "SHA", "PEK").doesNotContain("2400.00", "CAN", "LAX");
            else if (contents.contains("concurrent-owner-b"))
                assertThat(contents).contains("2400.00", "CAN", "LAX").doesNotContain("1800.00", "SHA", "PEK");
            else
                throw new AssertionError("unexpected owner request");
            enteredModel.countDown();
            try {
                if (!releaseModel.await(5, TimeUnit.SECONDS))
                    throw new IllegalStateException("timed out waiting to release concurrent model calls");
            }
            catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("model call was interrupted", error);
            }
            return response(new AssistantMessage("ok"));
        };
        var shared = new BookingAgentFactory(model, MessageWindowChatMemory.builder().maxMessages(10).build())
            .create(store, service);
        var callers = Executors.newFixedThreadPool(2);
        try {
            var first = callers.submit(() -> shared.answer(KEY, "concurrent-owner-a").answer());
            var second = callers.submit(() -> shared.answer(otherOwner, "concurrent-owner-b").answer());

            assertThat(enteredModel.await(5, TimeUnit.SECONDS)).isTrue();
            releaseModel.countDown();
            assertThat(first.get(5, TimeUnit.SECONDS)).isEqualTo("ok");
            assertThat(second.get(5, TimeUnit.SECONDS)).isEqualTo("ok");
        }
        finally {
            releaseModel.countDown();
            callers.shutdownNow();
        }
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
