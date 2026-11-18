package quick.start.boot.agentplatform.demo;

import java.util.Objects;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import jakarta.servlet.http.HttpSession;
import java.security.Principal;
import quick.start.boot.agentplatform.web.AgentSseSupport;
import quick.start.boot.agentplatform.web.TaskAccessAuthorizer;
import quick.start.boot.agentplatform.web.TaskOwnerResolver;
import quick.start.boot.agentplatform.web.TaskRunSseSupport;
import quick.start.boot.agentplatform.web.defaultprotocol.AgentSsePayload;
import quick.start.boot.agentplatform.state.TaskKey;
import reactor.core.publisher.Flux;
import org.springframework.beans.factory.annotation.Autowired;

@RestController
@RequestMapping("/api/booking")
public class BookingAssistantController {

    private static final BookingSseEventMapper BOOKING_SSE_MAPPER = new BookingSseEventMapper();

    private final BookingAssistantService assistant;

    private final AgentSseSupport sse;

    private final TaskOwnerResolver owners;

    private final TaskAccessAuthorizer access;

    @Autowired
    public BookingAssistantController(BookingAssistantService assistant, AgentSseSupport sse, TaskOwnerResolver owners,
            TaskAccessAuthorizer access) {
        this.assistant = Objects.requireNonNull(assistant, "assistant");
        this.sse = Objects.requireNonNull(sse, "sse");
        this.owners = Objects.requireNonNull(owners, "owners");
        this.access = Objects.requireNonNull(access, "access");
    }

    public BookingAssistantController(BookingAssistantService assistant, AgentSseSupport sse,
            TaskOwnerResolver owners) {
        this(assistant, sse, owners, TaskAccessAuthorizer.allowAll());
    }

    @GetMapping("/task")
    public BookingAssistantService.TaskView task(Principal principal) {
        return assistant.taskView(owner(principal));
    }

    @PostMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<AgentSsePayload>> stream(Principal principal, @RequestBody ChatRequest request,
            HttpSession session) {
        var task = owner(principal);
        return sse.adapt(assistant.answer(task, session.getId(), request.interactionId(), request.message()),
                BOOKING_SSE_MAPPER);
    }

    @GetMapping(value = "/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<TaskEventPayload>> events(Principal principal,
            @RequestHeader(name = "Last-Event-ID", required = false) String lastEventId,
            @RequestParam(name = "after", required = false) Long after) {
        long cursor = TaskRunSseSupport.parseCursor(lastEventId, after);
        return TaskRunSseSupport.adapt(assistant.eventsAfter(owner(principal), cursor, 100),
                event -> new TaskEventPayload(event.cursor(), event.resultingVersion(), summary(event.eventType())));
    }

    private TaskKey owner(Principal principal) {
        var task = Objects.requireNonNull(owners.resolve(principal), "task owner");
        access.authorize(principal, task);
        return task;
    }

    private static String summary(String eventType) {
        return switch (eventType) {
            case "TASK_CREATED" -> "任务已创建。";
            case "RUN_STARTED" -> "助手已开始处理。";
            case "INPUT_REQUESTED" -> "助手等待你的下一条自然语言消息。";
            case "INPUT_RECEIVED" -> "已收到补充消息。";
            case "TASK_STATE_UPDATED" -> "任务状态已通过服务端校验并保存。";
            case "APPROVAL_REQUESTED" -> "任务进入待审批状态。";
            case "APPROVAL_GRANTED" -> "审批已通过。";
            case "APPROVAL_REJECTED" -> "审批未通过，任务已停止。";
            case "BOOKING_COMPLETED" -> "任务已完成。";
            default -> "任务进度已记录。";
        };
    }

    public record ChatRequest(String interactionId, String message) {
    }

    public record TaskEventPayload(long cursor, long taskVersion, String summary) {
    }

}
