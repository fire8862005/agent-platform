package quick.start.boot.agentplatform.demo;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import reactor.core.publisher.Flux;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import quick.start.boot.agentplatform.sample.booking.BookingAgent;
import quick.start.boot.agentplatform.sample.booking.BookingAgentFactory;
import quick.start.boot.agentplatform.sample.booking.BookingRunFlow;
import quick.start.boot.agentplatform.sample.booking.BookingService;
import quick.start.boot.agentplatform.sample.booking.BookingTask;
import quick.start.boot.agentplatform.springai.AgentRequestValidationException;
import quick.start.boot.agentplatform.springai.AgentStreamEvent;
import quick.start.boot.agentplatform.state.TaskKey;
import quick.start.boot.agentplatform.state.TaskRunEvent;
import quick.start.boot.agentplatform.state.TaskRunSnapshot;
import quick.start.boot.agentplatform.state.TaskRunStatus;
import quick.start.boot.agentplatform.state.TaskSnapshot;
import quick.start.boot.agentplatform.state.TaskStateStore;
import quick.start.boot.agentplatform.state.TaskRunStreamSupport;

/**
 * 协调本地预订样例的自然语言交互与持久化任务状态。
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

    /** 初始化样例输入；已有 RUNNING 留给显式中断处置，避免另一实例误开放活跃任务。 */
    public void initialize(TaskKey owner) {
        requireOwner(owner);
        var departure = clock.instant().atZone(clock.getZone()).toLocalDate().plusDays(30);
        bookings.create(owner,
                new BookingTask.Constraints(new BookingTask.Trip(departure, "SHA", "PEK"), new BigDecimal("1800.00")));
        var run = runs.start(owner, BOOKING_TASK_ID, eventId());
        if (run.status() == TaskRunStatus.CREATED) {
            run = runs.begin(owner, run, eventId());
            runs.requestInput(owner, run, interactionId(), continuationPrompt(owner), eventId());
        }
    }

    /** 可信管理入口核对本地样例后显式恢复；活跃或已变化的运行由框架拒绝。 */
    public void recoverInterrupted(TaskKey owner) {
        requireOwner(owner);
        runs.recoverExpired(owner, interactionId(), continuationPrompt(owner));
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
        var observedTaskVersion = new AtomicLong(-1);
        var nextInteractionId = interactionId();
        return runs.streams()
            .resumeInput(owner, interactionId, TaskRunSnapshot::state, "INPUT_RECEIVED", interactionId, claimed -> {
                log.info("订票助手开始处理自然语言请求。");
                observedTaskVersion.set(taskState.load(owner).version());
                return TaskRunStreamSupport.ManagedExecution
                    .from(agent.streamExecution(owner, conversationId, message));
            }, (claimed, answer) -> parkForInput(owner, claimed, claimed, observedTaskVersion.get(), nextInteractionId),
                    (claimed, current, termination) -> parkForInput(owner, claimed, current, observedTaskVersion.get(),
                            nextInteractionId));
    }

    private TaskRunStreamSupport.Update<BookingRunFlow.State> parkForInput(TaskKey owner,
            TaskRunSnapshot<BookingRunFlow.State> claimed, TaskRunSnapshot<BookingRunFlow.State> current,
            long observedTaskVersion, String interactionId) {
        var latestTask = taskState.load(owner);
        long initialVersion = observedTaskVersion < 0 ? latestTask.version() : observedTaskVersion;
        var update = runs.parkForInput(claimed, current, initialVersion, latestTask.version(), interactionId,
                continuationPrompt(latestTask.state()));
        if (update != null)
            log.info("订票助手已整理当前方案，任务等待用户继续补充或调整。");
        return update;
    }

    private String continuationPrompt(TaskKey owner) {
        return continuationPrompt(taskState.load(owner).state());
    }

    private String continuationPrompt(BookingTask task) {
        return planSummary(task) + "\n如果方案符合预期，可以继续补充或调整条件；确认后再进入后续订票步骤。";
    }

    private String planSummary(BookingTask task) {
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
