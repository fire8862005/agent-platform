package quick.start.boot.agentplatform.demo;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;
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
import quick.start.boot.agentplatform.web.AgentSseSupport;
import quick.start.boot.agentplatform.web.config.AgentSseProperties;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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
        var assistant = new BookingAssistantService(bookings, taskState,
                new BookingRunFlow(runStore, "test-node", Duration.ofSeconds(30)),
                new BookingAgentFactory(model, MessageWindowChatMemory.builder().maxMessages(10).build()), clock);
        assistant.initialize(OWNER);

        var events = assistant
            .answer(OWNER, "conversation-1", assistant.taskView(OWNER).pendingInteractionId(), "请把预算调整到 2200 元")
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
        var durable = assistant.eventsAfter(OWNER, 0, 100);
        assertThat(durable.get(durable.size() - 2).resultingVersion()).isEqualTo(durable.getLast().resultingVersion());
        assertThat(runStore.load(OWNER).lease()).isNull();
        assertThat(assistant.eventsAfter(OWNER, 0, 100)).extracting("payload").doesNotContain("请把预算调整到 2200 元");
    }

    @Test
    void failedModelFollowUpKeepsTheSavedBudgetAndDoesNotClaimRollback() {
        var jdbc = database();
        var json = new ObjectMapper();
        var taskState = new JdbcTaskStateStore<>(jdbc, json, BookingTask.class);
        var runStore = new JdbcTaskRunStore<>(jdbc, json, BookingRunFlow.State.class);
        var clock = Clock.fixed(Instant.parse("2030-01-01T00:00:00Z"), ZoneOffset.UTC);
        var bookings = new BookingService(taskState, gateway(), clock);
        ChatModel model = new ChatModel() {
            @Override
            public ChatResponse call(org.springframework.ai.chat.prompt.Prompt request) {
                if (request.getInstructions().stream().anyMatch(ToolResponseMessage.class::isInstance))
                    throw new IllegalStateException("model follow-up failed");
                return new ChatResponse(List.of(new Generation(answerFor(request))));
            }

            @Override
            public Flux<ChatResponse> stream(org.springframework.ai.chat.prompt.Prompt request) {
                return Flux.defer(() -> Flux.just(call(request)));
            }
        };
        var assistant = new BookingAssistantService(bookings, taskState,
                new BookingRunFlow(runStore, "sample-" + java.util.UUID.randomUUID(), java.time.Duration.ofSeconds(30)),
                new BookingAgentFactory(model, MessageWindowChatMemory.builder().maxMessages(10).build()), clock);
        assistant.initialize(OWNER);

        var frames = new AgentSseSupport(new AgentSseProperties(Duration.ZERO))
            .adapt(assistant.answer(OWNER, "conversation-failed", assistant.taskView(OWNER).pendingInteractionId(),
                    "请把预算调整到 2200 元"), new BookingSseEventMapper())
            .collectList()
            .block(Duration.ofSeconds(10));

        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
            var task = assistant.taskView(OWNER);
            assertThat(task.maxTotalCny()).isEqualTo("2200.00");
            assertThat(task.runStatus()).isEqualTo(TaskRunStatus.WAITING_FOR_INPUT.name());
            assertThat(task.pendingPrompt()).contains("总预算：¥2200.00");
        });
        assertThat(assistant.eventsAfter(OWNER, 0, 100)).extracting("eventType")
            .containsSubsequence("INPUT_RECEIVED", "TASK_STATE_UPDATED", "INPUT_REQUESTED");
        assertThat(frames).filteredOn(frame -> "error".equals(frame.event()))
            .singleElement()
            .satisfies(frame -> assertThat(frame.data().notice()).contains("订票请求未完成", "以任务状态为准")
                .doesNotContain("未变更", "重试", "model follow-up failed"));
    }

    @Test
    void concurrentAndStaleSubmissionsCannotConsumeANewerInteraction() throws Exception {
        var jdbc = database();
        var json = new ObjectMapper();
        var state = new JdbcTaskStateStore<>(jdbc, json, BookingTask.class);
        var runs = new BookingRunFlow(new JdbcTaskRunStore<>(jdbc, json, BookingRunFlow.State.class),
                "sample-" + java.util.UUID.randomUUID(), java.time.Duration.ofSeconds(30));
        var clock = Clock.fixed(Instant.parse("2030-01-01T00:00:00Z"), ZoneOffset.UTC);
        var modelCalls = new AtomicInteger();
        var started = new CountDownLatch(1);
        var finish = Sinks.<ChatResponse>one();
        ChatModel model = new ChatModel() {
            @Override
            public ChatResponse call(org.springframework.ai.chat.prompt.Prompt request) {
                throw new AssertionError("expected streaming execution");
            }

            @Override
            public Flux<ChatResponse> stream(org.springframework.ai.chat.prompt.Prompt request) {
                modelCalls.incrementAndGet();
                started.countDown();
                return finish.asMono().flux();
            }
        };
        var assistant = new BookingAssistantService(new BookingService(state, gateway(), clock), state, runs,
                new BookingAgentFactory(model, MessageWindowChatMemory.builder().maxMessages(10).build()), clock);
        assistant.initialize(OWNER);
        var mvc = MockMvcBuilders
            .standaloneSetup(new BookingAssistantController(assistant,
                    new AgentSseSupport(new AgentSseProperties(Duration.ZERO)), ignored -> OWNER))
            .setControllerAdvice(new ApiExceptionHandler())
            .build();
        String originalId = runs.load(OWNER).pendingInteraction().id();
        byte[] body = json.writeValueAsBytes(Map.of("interactionId", originalId, "message", "确认当前方案"));
        mvc.perform(post("/api/booking/stream").contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsBytes(Map.of("message", "确认当前方案"))))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

        var first = submit(mvc, body);
        String concurrent;
        try {
            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
            concurrent = readStream(mvc, submit(mvc, body));
        }
        finally {
            finish.tryEmitValue(new ChatResponse(List.of(new Generation(new AssistantMessage("已记录")))));
        }
        assertThat(readStream(mvc, first)).contains("event:interaction");
        var next = runs.load(OWNER);
        String stale = readStream(mvc, submit(mvc, body));

        assertThat(modelCalls).hasValue(1);
        assertThat(List.of(concurrent, stale))
            .allSatisfy(rejected -> assertThat(rejected).contains("event:error", "INTERACTION_STALE")
                .doesNotContain("event:start", "event:interaction"));
        assertThat(runs.load(OWNER)).isEqualTo(next);
        mvc.perform(get("/api/booking/task"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.pendingInteractionId").value(next.pendingInteraction().id()));
    }

    @Test
    void cancelledDeliveryDoesNotReopenInputWhileBookingToolCanStillSave() throws Exception {
        var jdbc = database();
        var json = new ObjectMapper();
        var state = spy(new JdbcTaskStateStore<>(jdbc, json, BookingTask.class));
        var runs = new BookingRunFlow(new JdbcTaskRunStore<>(jdbc, json, BookingRunFlow.State.class),
                "sample-" + java.util.UUID.randomUUID(), java.time.Duration.ofSeconds(30));
        var clock = Clock.fixed(Instant.parse("2030-01-01T00:00:00Z"), ZoneOffset.UTC);
        var saving = new CountDownLatch(1);
        var releaseSave = new CompletableFuture<Void>();
        doAnswer(call -> {
            saving.countDown();
            releaseSave.orTimeout(15, TimeUnit.SECONDS).join();
            // 模拟已接受写入的服务端：即使调用方取消，写入仍继续。
            Thread.interrupted();
            return call.callRealMethod();
        }).when(state).save(eq(OWNER), any());
        ChatModel model = TestChatModels.create();
        when(model.stream(any(Prompt.class)))
            .thenAnswer(call -> Flux.just(new ChatResponse(List.of(new Generation(answerFor(call.getArgument(0)))))));
        var assistant = new BookingAssistantService(new BookingService(state, gateway(), clock), state, runs,
                new BookingAgentFactory(model, MessageWindowChatMemory.builder().build()), clock);
        assistant.initialize(OWNER);
        var original = runs.load(OWNER).pendingInteraction().id();
        var sse = new AgentSseSupport(new AgentSseProperties(Duration.ZERO));
        var mapper = new BookingSseEventMapper();
        String message = "请把预算调整到 2200 元";
        long cursor = assistant.taskView(OWNER).eventCursor();
        var old = sse.adapt(assistant.answer(OWNER, "booking-cancel", original, message), mapper).subscribe();
        try {
            assertThat(saving.await(5, TimeUnit.SECONDS)).isTrue();
            old.dispose();

            var during = assistant.taskView(OWNER);
            String submitted = java.util.Objects.requireNonNullElse(during.pendingInteractionId(), original);
            var rejected = sse.adapt(assistant.answer(OWNER, "booking-cancel", submitted, message), mapper)
                .next()
                .block(Duration.ofSeconds(5));
            assertThat(rejected).isNotNull().satisfies(frame -> {
                assertThat(frame.event()).isEqualTo("error");
                assertThat(frame.data().code()).isEqualTo("INTERACTION_STALE");
            });
            assertThat(during.runStatus()).isEqualTo("RUNNING");
            assertThat(during.pendingInteractionId()).isNull();
        }
        finally {
            old.dispose();
            releaseSave.complete(null);
        }
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
            var settled = assistant.taskView(OWNER);
            assertThat(settled.runStatus()).isEqualTo("WAITING_FOR_INPUT");
            assertThat(settled.pendingInteractionId()).isNotBlank().isNotEqualTo(original);
            assertThat(settled.pendingPrompt()).contains("2200.00");
        });
        assertThat(assistant.eventsAfter(OWNER, cursor, 100)).extracting("eventType")
            .containsExactly("INPUT_RECEIVED", "TASK_STATE_UPDATED", "INPUT_REQUESTED");

        String fresh = assistant.taskView(OWNER).pendingInteractionId();
        when(model.stream(any(Prompt.class)))
            .thenReturn(Flux.just(new ChatResponse(List.of(new Generation(new AssistantMessage("已记录"))))));
        var next = sse.adapt(assistant.answer(OWNER, "booking-cancel", fresh, "确认当前方案"), mapper)
            .collectList()
            .block(Duration.ofSeconds(10));
        assertThat(next).extracting("event").contains("start", "interaction").doesNotContain("error");
    }

    private static MvcResult submit(MockMvc mvc, byte[] body) throws Exception {
        return mvc.perform(post("/api/booking/stream").contentType(MediaType.APPLICATION_JSON).content(body))
            .andReturn();
    }

    private static String readStream(MockMvc mvc, MvcResult request) throws Exception {
        return mvc.perform(asyncDispatch(request))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
    }

    @Test
    void httpReplayPagesDurableEventsAndRestoresThePendingPromptWithoutCallingTheModel() throws Exception {
        var jdbc = database();
        var json = new ObjectMapper();
        var state = new JdbcTaskStateStore<>(jdbc, json, BookingTask.class);
        var runs = new BookingRunFlow(new JdbcTaskRunStore<>(jdbc, json, BookingRunFlow.State.class),
                "sample-" + java.util.UUID.randomUUID(), java.time.Duration.ofSeconds(30));
        var clock = Clock.fixed(Instant.parse("2030-01-01T00:00:00Z"), ZoneOffset.UTC);
        var modelCalls = new AtomicInteger();
        ChatModel model = request -> {
            modelCalls.incrementAndGet();
            throw new AssertionError("replay started a model call");
        };
        var assistant = new BookingAssistantService(new BookingService(state, gateway(), clock), state, runs,
                new BookingAgentFactory(model, MessageWindowChatMemory.builder().maxMessages(10).build()), clock);
        assistant.initialize(OWNER);
        var waiting = runs.load(OWNER);
        for (int i = 0; i < 51; i++) {
            var running = runs.submitInput(OWNER, waiting.pendingInteraction().id());
            waiting = runs.requestInput(OWNER, running, "input-" + i, "pending prompt " + i, "pending-" + i);
        }
        var mvc = MockMvcBuilders.standaloneSetup(new BookingAssistantController(assistant,
                new AgentSseSupport(new AgentSseProperties(Duration.ZERO)), ignored -> OWNER, (principal, owner) -> {
                    if (principal == null || !owner.subject().equals(principal.getName())) {
                        throw new ResponseStatusException(HttpStatus.FORBIDDEN);
                    }
                }))
            .build();

        mvc.perform(get("/api/booking/events").principal(() -> "other-user")).andExpect(status().isForbidden());
        var first = replayPage(mvc, 0);
        var second = replayPage(mvc, first.getLast());
        assertThat(first).hasSize(100).isSorted().doesNotHaveDuplicates();
        assertThat(second).isNotEmpty().allMatch(cursor -> cursor > first.getLast()).isSorted().doesNotHaveDuplicates();
        assertThat(second.getLast()).isEqualTo(waiting.eventCursor());
        mvc.perform(get("/api/booking/task").principal(OWNER::subject))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.eventCursor").value(waiting.eventCursor()))
            .andExpect(jsonPath("$.runStatus").value("WAITING_FOR_INPUT"))
            .andExpect(jsonPath("$.pendingPrompt").value("pending prompt 50"));
        assertThat(modelCalls).hasValue(0);
    }

    private static List<Long> replayPage(MockMvc mvc, long cursor) throws Exception {
        var request = mvc.perform(get("/api/booking/events").principal(OWNER::subject).header("Last-Event-ID", cursor))
            .andReturn();
        var response = mvc.perform(asyncDispatch(request)).andExpect(status().isOk()).andReturn().getResponse();
        var body = response.getContentAsString();
        assertThat(body).contains("event:task").doesNotContain("event:delta", "pending prompt");
        return body.lines()
            .filter(line -> line.startsWith("id:"))
            .map(line -> Long.parseLong(line.substring(3).trim()))
            .toList();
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
        var assistant = new BookingAssistantService(bookings, taskState,
                new BookingRunFlow(runStore, "sample-" + java.util.UUID.randomUUID(), java.time.Duration.ofSeconds(30)),
                new BookingAgentFactory(model, MessageWindowChatMemory.builder().maxMessages(10).build()), clock);
        assistant.initialize(OWNER);

        var events = assistant
            .answer(OWNER, "conversation-no-change", assistant.taskView(OWNER).pendingInteractionId(), "不需要修改了")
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
        var assistant = new BookingAssistantService(bookings, taskState,
                new BookingRunFlow(runStore, "sample-" + java.util.UUID.randomUUID(), java.time.Duration.ofSeconds(30)),
                new BookingAgentFactory(model, MessageWindowChatMemory.builder().maxMessages(10).build()), clock);
        assistant.initialize(OWNER);

        var events = assistant
            .answer(OWNER, "conversation-missing-budget", assistant.taskView(OWNER).pendingInteractionId(), "预算要换")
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
