package quick.start.boot.agentplatform.demo;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import quick.start.boot.agentplatform.sample.booking.BookingAgent;
import quick.start.boot.agentplatform.sample.booking.BookingAgentFactory;
import quick.start.boot.agentplatform.sample.booking.BookingRunFlow;
import quick.start.boot.agentplatform.sample.booking.BookingService;
import quick.start.boot.agentplatform.sample.booking.BookingTask;
import quick.start.boot.agentplatform.springai.AgentContentFormat;
import quick.start.boot.agentplatform.springai.AgentRequestValidationException;
import quick.start.boot.agentplatform.springai.AgentStreamEvent;
import quick.start.boot.agentplatform.state.TaskKey;
import quick.start.boot.agentplatform.state.TaskRunEvent;
import quick.start.boot.agentplatform.state.TaskRunSnapshot;
import quick.start.boot.agentplatform.state.TaskRunStatus;
import quick.start.boot.agentplatform.state.TaskRunInteraction;
import quick.start.boot.agentplatform.state.TaskSnapshot;
import quick.start.boot.agentplatform.state.TaskStateStore;

/**
 * Coordinates the local demo's natural-language turn with its durable task interaction.
 */
public final class BookingAssistantService {

    private static final Logger log = LoggerFactory.getLogger(BookingAssistantService.class);

    private static final String BOOKING_TASK_ID = "booking-assistant";

    private static final int MAX_MESSAGE_LENGTH = 2000;

    private final BookingService bookings;

    private final TaskStateStore<BookingTask> taskState;

    private final BookingRunFlow runs;

    private final BookingAgent agent;

    private final Clock clock;

    public BookingAssistantService(BookingService bookings, TaskStateStore<BookingTask> taskState, BookingRunFlow runs,
            BookingAgentFactory agents, Clock clock) {
        this.bookings = Objects.requireNonNull(bookings, "bookings");
        this.taskState = Objects.requireNonNull(taskState, "taskState");
        this.runs = Objects.requireNonNull(runs, "runs");
        this.agent = Objects.requireNonNull(agents, "agents").create(taskState, bookings);
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /** Seeds a fresh local task or reparks a run interrupted by a process restart. */
    public void initialize(TaskKey owner) {
        requireOwner(owner);
        var departure = clock.instant().atZone(clock.getZone()).toLocalDate().plusDays(30);
        bookings.create(owner,
                new BookingTask.Constraints(new BookingTask.Trip(departure, "SHA", "PEK"), new BigDecimal("1800.00")));
        var run = runs.start(owner, BOOKING_TASK_ID, eventId());
        if (run.status() == TaskRunStatus.CREATED) {
            run = runs.begin(owner, run, eventId());
        }
        if (run.status() == TaskRunStatus.RUNNING) {
            runs.requestInput(owner, run, interactionId(), continuationPrompt(owner), eventId());
        }
    }

    public TaskView taskView(TaskKey owner) {
        requireOwner(owner);
        var task = taskState.load(owner);
        var run = runs.load(owner);
        var state = task.state();
        var trip = state.constraints().trip();
        var pending = run.pendingInteraction();
        return new TaskView(BOOKING_TASK_ID, task.version(), run.eventCursor(), run.status().name(),
                state.phase().name(), trip.date().toString(), trip.origin(), trip.destination(),
                state.constraints().maxTotalCny().toPlainString(), Objects.requireNonNullElse(state.orderId(), ""),
                pending == null ? "" : pending.prompt(), pending == null ? null : pending.id());
    }

    public TaskSnapshot<BookingTask> taskSnapshot(TaskKey owner) {
        requireOwner(owner);
        return taskState.load(owner);
    }

    public List<TaskRunEvent> eventsAfter(TaskKey owner, long cursor, int limit) {
        requireOwner(owner);
        return runs.eventsAfter(owner, cursor, limit);
    }

    public Flux<AgentStreamEvent> answer(TaskKey owner, String conversationId, String interactionId, String message) {
        requireOwner(owner);
        requireMessage(conversationId, message);
        if (interactionId == null || interactionId.isBlank() || interactionId.length() > 128)
            throw new AgentRequestValidationException("interaction ID is required");
        return Flux.defer(() -> {
            var active = runs.submitInput(owner, interactionId);
            log.info("订票助手开始处理自然语言请求。");
            long observedTaskVersion = taskState.load(owner).version();
            var executionId = new AtomicReference<String>();
            var execution = agent.streamExecution(owner, conversationId, message);
            // The single JDBC transition outlives SSE delivery.
            var park = execution.toolsDrained()
                .then(Mono.fromCallable(() -> parkForInput(owner, active, observedTaskVersion))
                    .subscribeOn(Schedulers.boundedElastic()))
                .doOnError(failure -> log.warn("订票任务恢复等待失败，需核对当前状态：{}。", failure.getClass().getSimpleName()))
                .cache();
            return execution.events()
                .doOnNext(event -> executionId.set(event.executionId()))
                .doOnError(error -> recoverAfterDelivery(park))
                .concatWith(park.map(pending -> {
                    var id = Objects.requireNonNullElse(executionId.get(), "execution-" + UUID.randomUUID());
                    log.info("订票助手已整理当前方案，任务等待用户继续补充或调整。");
                    return new AgentStreamEvent.InteractionRequested(id, pending.id(),
                            pending.type() == TaskRunInteraction.Type.APPROVAL ? "APPROVAL" : "CLARIFICATION",
                            pending.prompt(), AgentContentFormat.PLAIN_TEXT);
                }))
                .doOnCancel(() -> recoverAfterDelivery(park));
        });
    }

    private static void recoverAfterDelivery(Mono<TaskRunInteraction> park) {
        park.subscribe(ignored -> {
        }, ignored -> {
        });
    }

    private TaskRunInteraction parkForInput(TaskKey owner, TaskRunSnapshot<BookingRunFlow.State> active,
            long observedTaskVersion) {
        var currentRun = runs.load(owner);
        if (currentRun.status() != TaskRunStatus.RUNNING || currentRun.version() != active.version())
            return null;
        long latestTaskVersion = taskState.load(owner).version();
        if (latestTaskVersion != observedTaskVersion) {
            currentRun = runs.recordTaskStateChange(owner, currentRun, latestTaskVersion, eventId());
        }
        return runs.requestInput(owner, currentRun, interactionId(), continuationPrompt(owner), eventId())
            .pendingInteraction();
    }

    private String continuationPrompt(TaskKey owner) {
        return planSummary(owner) + "\n如果方案符合预期，可以继续补充或调整条件；确认后再进入后续订票步骤。";
    }

    private String planSummary(TaskKey owner) {
        var task = taskState.load(owner).state();
        var trip = task.constraints().trip();
        return "当前方案（最终版）：\n" + "- 出发日期：" + trip.date() + "\n" + "- 行程：" + placeName(trip.origin()) + " → "
                + placeName(trip.destination()) + "\n" + "- 总预算：¥" + task.constraints().maxTotalCny().toPlainString();
    }

    private String placeName(String code) {
        return switch (code) {
            case "SHA" -> "上海";
            case "PEK" -> "北京";
            case "HGH" -> "杭州";
            case "CAN" -> "广州";
            default -> code;
        };
    }

    private static void requireOwner(TaskKey owner) {
        Objects.requireNonNull(owner, "owner");
    }

    private static void requireMessage(String conversationId, String message) {
        if (conversationId == null || conversationId.isBlank())
            throw new IllegalArgumentException("conversation is required");
        if (message == null || message.isBlank() || message.length() > MAX_MESSAGE_LENGTH)
            throw new IllegalArgumentException("message must contain 1..2000 characters");
    }

    private static String interactionId() {
        return "input-" + UUID.randomUUID();
    }

    private static String eventId() {
        return UUID.randomUUID().toString();
    }

    public record TaskView(String taskId, long version, long eventCursor, String runStatus, String phase, String date,
            String origin, String destination, String maxTotalCny, String orderId, String pendingPrompt,
            String pendingInteractionId) {
    }

}
