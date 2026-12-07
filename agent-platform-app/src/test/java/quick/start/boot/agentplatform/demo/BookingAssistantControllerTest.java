package quick.start.boot.agentplatform.demo;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import quick.start.boot.agentplatform.core.EvidenceRecord;
import quick.start.boot.agentplatform.core.ToolEvidence;
import quick.start.boot.agentplatform.sample.booking.BookingRunFlow;
import quick.start.boot.agentplatform.springai.AgentExecutionException;
import quick.start.boot.agentplatform.springai.AgentStreamEvent;
import quick.start.boot.agentplatform.springai.AgentContentFormat;
import quick.start.boot.agentplatform.state.TaskRunEvent;
import quick.start.boot.agentplatform.state.TaskRunInteraction;
import quick.start.boot.agentplatform.state.TaskRunSnapshot;
import quick.start.boot.agentplatform.state.TaskRunStatus;
import quick.start.boot.agentplatform.state.TaskKey;
import quick.start.boot.agentplatform.state.TaskSnapshot;
import quick.start.boot.agentplatform.web.AgentSseSupport;
import quick.start.boot.agentplatform.web.TaskAccessAuthorizer;
import quick.start.boot.agentplatform.web.config.AgentSseProperties;
import reactor.core.publisher.Flux;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class BookingAssistantControllerTest {

    private static final TaskKey OWNER = new TaskKey("tenant-a", "alice", "booking-assistant");

    @Test
    void ownerIsResolvedFromTheServerAuthenticatedPrincipal() throws Exception {
        var owner = new TaskKey("tenant-a", "bob", "booking-assistant");
        var assistant = mock(BookingAssistantService.class);
        when(assistant.taskView(owner)).thenReturn(new BookingAssistantService.TaskView("booking-assistant", 0, 1,
                "CREATED", "DRAFT", LocalDate.of(2030, 2, 1).toString(), "SHA", "PEK", "1800.00", "", "", null));
        var controller = new BookingAssistantController(assistant,
                new AgentSseSupport(new AgentSseProperties(Duration.ZERO)), principal -> {
                    if (principal == null)
                        throw new IllegalArgumentException("authenticated user is required");
                    return new TaskKey("tenant-a", principal.getName(), "booking-assistant");
                });
        var mvc = MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(new ApiExceptionHandler()).build();

        mvc.perform(get("/api/booking/task").principal(() -> "bob")).andExpect(status().isOk());

        verify(assistant).taskView(owner);
    }

    @Test
    void taskAccessHookRunsAfterOwnerResolution() throws Exception {
        var owner = new TaskKey("tenant-a", "bob", "booking-assistant");
        var assistant = mock(BookingAssistantService.class);
        when(assistant.taskView(owner)).thenReturn(new BookingAssistantService.TaskView("booking-assistant", 0, 1,
                "CREATED", "DRAFT", LocalDate.of(2030, 2, 1).toString(), "SHA", "PEK", "1800.00", "", "", null));
        var controller = new BookingAssistantController(assistant,
                new AgentSseSupport(new AgentSseProperties(Duration.ZERO)), principal -> owner,
                (principal, task) -> assertThat(task).isEqualTo(owner));

        MockMvcBuilders.standaloneSetup(controller)
            .setControllerAdvice(new ApiExceptionHandler())
            .build()
            .perform(get("/api/booking/task").principal(() -> "bob"))
            .andExpect(status().isOk());
    }

    @Test
    void taskSummaryIsReadOnlyAndConversationUsesTheServerSession() throws Exception {
        var assistant = mock(BookingAssistantService.class);
        when(assistant.taskView(OWNER))
            .thenReturn(new BookingAssistantService.TaskView("booking-assistant", 2, 4, "WAITING_FOR_INPUT", "DRAFT",
                    LocalDate.of(2030, 2, 1).toString(), "SHA", "PEK", "1800.00", "", "请继续描述出行条件", "input-1"));
        when(assistant.answer(org.mockito.ArgumentMatchers.eq(OWNER), anyString(), anyString(), anyString()))
            .thenReturn(Flux.just(new AgentStreamEvent.Start("execution-1"),
                    new AgentStreamEvent.Delta("execution-1", "已收到", AgentContentFormat.PLAIN_TEXT)));
        var controller = new BookingAssistantController(assistant,
                new AgentSseSupport(new AgentSseProperties(Duration.ZERO)), ignored -> OWNER);
        var mvc = MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(new ApiExceptionHandler()).build();

        mvc.perform(get("/api/booking/task"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.phase").value("DRAFT"))
            .andExpect(jsonPath("$.origin").value("SHA"))
            .andExpect(jsonPath("$.destination").value("PEK"))
            .andExpect(jsonPath("$.editable").doesNotExist());

        var session = new MockHttpSession();
        var emitted = controller
            .stream(null, new BookingAssistantController.ChatRequest("input-1", "预算调整到2200元"), session)
            .collectList()
            .block(Duration.ofSeconds(5));
        assertThat(emitted).hasSize(2);
        verify(assistant).answer(OWNER, session.getId(), "input-1", "预算调整到2200元");
    }

    @Test
    void taskEventsResumeAfterLastEventIdAndDoNotExposeConversationText() {
        var assistant = mock(BookingAssistantService.class);
        when(assistant.eventsAfter(org.mockito.ArgumentMatchers.eq(OWNER), anyLong(),
                org.mockito.ArgumentMatchers.eq(100)))
            .thenReturn(List.of(new TaskRunEvent(3, "event-3", "TASK_STATE_UPDATED", "3", 4,
                    Instant.parse("2030-01-01T00:00:00Z"))));
        var controller = new BookingAssistantController(assistant,
                new AgentSseSupport(new AgentSseProperties(Duration.ZERO)), ignored -> OWNER);

        var events = controller.events(null, "2", null).collectList().block(Duration.ofSeconds(5));

        assertThat(events).singleElement().satisfies(event -> {
            assertThat(event.id()).isEqualTo("3");
            assertThat(event.event()).isEqualTo("task");
            assertThat(event.data().summary()).contains("服务端校验");
            assertThat(event.data().toString()).doesNotContain("input-3", "message text");
        });
        verify(assistant).eventsAfter(OWNER, 2, 100);
    }

    @Test
    void bookingStreamShowsBusinessNoticeAndKeepsRawEvidenceInTheExecutionResult() {
        var evidence = new ToolEvidence("amend_booking_constraints", ToolEvidence.CALLBACK_SOURCE,
                Map.of("date", "下周五"),
                Map.of("status", "rejected", "code", "INVALID_PROPOSAL", "reason", "invalid proposal JSON"),
                EvidenceRecord.Status.SUCCEEDED, Instant.parse("2030-01-01T00:00:00Z"), 3);
        var failure = new AgentExecutionException("execution-booking", List.of(evidence),
                new IllegalArgumentException("internal details"));
        var assistant = mock(BookingAssistantService.class);
        when(assistant.answer(org.mockito.ArgumentMatchers.eq(OWNER), anyString(), anyString(), anyString()))
            .thenReturn(Flux.error(failure));
        var controller = new BookingAssistantController(assistant,
                new AgentSseSupport(new AgentSseProperties(Duration.ZERO)), ignored -> OWNER);

        var events = controller
            .stream(null, new BookingAssistantController.ChatRequest("input-1", "把日期改到下周五"), new MockHttpSession())
            .collectList()
            .block(Duration.ofSeconds(5));

        assertThat(events).singleElement().satisfies(event -> {
            assertThat(event.event()).isEqualTo("error");
            assertThat(event.data().notice()).contains("模型未按结构化补丁格式提交", "以任务状态为准");
            assertThat(failure.evidence()).containsExactly(evidence);
            assertThat(event.data().toString()).doesNotContain("evidence", "下周五", "模型提议格式无效");
            assertThat(event.data().notice()).doesNotContain("internal details", "下周五");
        });
    }

}
