package quick.start.boot.agentplatform.sample.booking;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import quick.start.boot.agentplatform.state.JdbcTaskRunStore;
import quick.start.boot.agentplatform.state.JdbcTaskStateStore;
import quick.start.boot.agentplatform.state.TaskKey;
import quick.start.boot.agentplatform.state.TaskRunEvent;
import quick.start.boot.agentplatform.state.TaskRunInteraction;
import quick.start.boot.agentplatform.state.TaskRunStatus;
import tools.jackson.databind.ObjectMapper;
import static quick.start.boot.agentplatform.sample.booking.BookingTask.*;

/** * 演示如何持久化等待输入或审批的任务，以及如何由应用显式恢复。 */
public final class BookingRunDemo {

    private static final String RUN_ID = "demo-booking-run";

    private static final String BOOKING_ID = "demo-booking";

    private static final String OFFER_ID = "demo-flight";

    private final java.util.function.BiFunction<Path, String, JdbcTemplate> database;

    BookingRunDemo(java.util.function.BiFunction<Path, String, JdbcTemplate> database) {
        this.database = java.util.Objects.requireNonNull(database, "database");
    }

    public static void main(String[] args) throws Exception {
        if (args.length > 1)
            throw new IllegalArgumentException("File workspaces are retired; configure PostgreSQL schemas");
        var result = new BookingRunDemo((ignored, resource) -> BookingDemo
            .database(resource.equals("airline-schema.sql") ? "booking_run_airline" : "booking_run_task", resource))
            .execute(args, Path.of("target", "booking-run-demo"));
        System.out.println(new ObjectMapper().writeValueAsString(result));
    }

    Result execute(String[] args, Path defaultWorkspace) throws Exception {
        String command = args.length == 0 ? "all" : args[0];
        Path workspace = args.length < 2 ? defaultWorkspace : Path.of(args[1]);
        workspace = workspace.toAbsolutePath().normalize();
        var result = switch (command) {
            case "start" -> start(workspace);
            case "answer" -> answer(workspace);
            case "approve" -> approve(workspace);
            case "all" -> run(workspace);
            default -> throw new IllegalArgumentException("command must be start, answer, approve, or all");
        };
        return result;
    }

    Result run(Path workspace) throws Exception {
        start(workspace);
        answer(workspace);
        return approve(workspace);
    }

    Result start(Path workspace) throws Exception {
        var json = new ObjectMapper();
        TaskKey runKey = runKey();
        var flow = new BookingRunFlow(runStore(workspace, json), "sample-" + java.util.UUID.randomUUID(),
                java.time.Duration.ofSeconds(30));
        var run = flow.start(runKey, BOOKING_ID, "run-created");
        if (run.status() == TaskRunStatus.CREATED) {
            run = flow.requestInput(runKey, run, "trip-details", "请提供日期、航线和预算；格式：yyyy-MM-dd,SHA,PEK,1800.00",
                    "trip-details-requested");
        }
        return result(flow, runKey, bookingStatus(workspace, json));
    }

    Result answer(Path workspace) throws Exception {
        var json = new ObjectMapper();
        var flow = new BookingRunFlow(runStore(workspace, json), "sample-" + java.util.UUID.randomUUID(),
                java.time.Duration.ofSeconds(30));
        TaskKey runKey = runKey();
        var run = flow.load(runKey);
        if (run.status() == TaskRunStatus.WAITING_FOR_INPUT) {
            var services = bookingServices(workspace, json);
            TaskKey bookingKey = bookingKey();
            var constraints = parseValidatedForm(LocalDate.now(Clock.systemUTC()).plusDays(30) + ",SHA,PEK,1800.00");
            services.service().create(bookingKey, constraints);
            run = flow.submitInput(runKey, "trip-details");
        }
        if (run.status() == TaskRunStatus.RUNNING && run.state().decision() == BookingRunFlow.Decision.NOT_REQUESTED) {
            var services = bookingServices(workspace, json);
            TaskKey bookingKey = bookingKey();
            var booking = services.tasks().load(bookingKey);
            if (booking.state().phase() == Phase.DRAFT) {
                var trip = booking.state().constraints().trip();
                var offer = new Offer(OFFER_ID, trip, new BigDecimal("1600.00"),
                        Clock.systemUTC().instant().plusSeconds(3600));
                services.airline().publish(offer);
                booking = services.service().select(bookingKey, new Selection(booking.version(), OFFER_ID));
            }
            if (booking.state().phase() == Phase.QUOTED) {
                String prompt = approvalPrompt(booking.state().offer());
                run = flow.requestApproval(runKey, run, "booking-approval", prompt, "booking-approval-requested");
            }
        }
        return result(flow, runKey, bookingStatus(workspace, json));
    }

    Result approve(Path workspace) throws Exception {
        var json = new ObjectMapper();
        var flow = new BookingRunFlow(runStore(workspace, json), "sample-" + java.util.UUID.randomUUID(),
                java.time.Duration.ofSeconds(30));
        TaskKey runKey = runKey();
        var run = flow.load(runKey);
        if (run.status() == TaskRunStatus.WAITING_FOR_APPROVAL) {
            System.out.println("模拟已认证用户批准；业务应用收到决定后显式启动下一轮 Agent 调用。");
            run = flow.decideApproval(runKey, run, "booking-approval", true, "booking-approval-granted");
        }
        if (run.status() == TaskRunStatus.RUNNING && run.state().decision() == BookingRunFlow.Decision.APPROVED) {
            var services = bookingServices(workspace, json);
            TaskKey bookingKey = bookingKey();
            var booking = services.tasks().load(bookingKey);
            if (booking.state().phase() == Phase.QUOTED)
                booking = services.service().confirm(bookingKey, booking.version());
            if (booking.state().phase() == Phase.SUBMITTING || booking.state().phase() == Phase.UNCERTAIN)
                booking = services.service().reconcile(bookingKey);
            if (booking.state().phase() == Phase.CONFIRMED) {
                var agent = new BookingAgent(new BookingAgent.Dependencies(services.tasks(), services.service()),
                        BookingDemo.scriptedModel());
                agent.answer(bookingKey, RUN_ID, "已批准，请提交该方案");
                booking = services.tasks().load(bookingKey);
            }
            if (booking.state().phase() == Phase.BOOKED)
                run = flow.complete(runKey, run, "booking-completed");
        }
        return result(flow, runKey, bookingStatus(workspace, json));
    }

    private static Result result(BookingRunFlow flow, TaskKey key, String bookingStatus) {
        var current = flow.load(key);
        var events = replay(flow, key);
        return new Result(current.status().name(), bookingStatus, current.pendingInteraction(), current.eventCursor(),
                events);
    }

    private String bookingStatus(Path workspace, ObjectMapper json) {
        try {
            return taskStore(workspace, json).load(bookingKey()).state().phase().name();
        }
        catch (org.springframework.dao.EmptyResultDataAccessException missing) {
            return "NOT_STARTED";
        }
    }

    private BookingServices bookingServices(Path workspace, ObjectMapper json) {
        var tasks = taskStore(workspace, json);
        var airline = new JdbcAirlineSimulator(database.apply(workspace.resolve("airline"), "airline-schema.sql"),
                Clock.systemUTC());
        return new BookingServices(tasks, new BookingService(tasks, airline, Clock.systemUTC()), airline);
    }

    private JdbcTaskStateStore<BookingTask> taskStore(Path workspace, ObjectMapper json) {
        return new JdbcTaskStateStore<>(database.apply(workspace.resolve("tasks"), "task-state-schema.sql"), json,
                BookingTask.class);
    }

    private JdbcTaskRunStore<BookingRunFlow.State> runStore(Path workspace, ObjectMapper json) {
        JdbcTemplate jdbc = database.apply(workspace.resolve("tasks"), "task-state-schema.sql");
        return new JdbcTaskRunStore<>(jdbc, json, BookingRunFlow.State.class);
    }

    private static Constraints parseValidatedForm(String value) {
        String[] fields = value.split(",", -1);
        if (fields.length != 4)
            throw new IllegalArgumentException(
                    "validated trip form must contain date, origin, destination, and budget");
        return new Constraints(new Trip(LocalDate.parse(fields[0]), fields[1], fields[2]), new BigDecimal(fields[3]));
    }

    private static String approvalPrompt(Offer offer) {
        return "确认预订 " + offer.trip().origin() + " → " + offer.trip().destination() + "，" + offer.trip().date()
                + "，总价 ¥" + offer.totalCny().toPlainString() + "？";
    }

    private static List<TaskRunEvent> replay(BookingRunFlow flow, TaskKey key) {
        var events = new ArrayList<TaskRunEvent>();
        long cursor = 0;
        while (true) {
            var page = flow.eventsAfter(key, cursor, 3);
            if (page.isEmpty())
                return List.copyOf(events);
            events.addAll(page);
            cursor = page.getLast().cursor();
        }
    }

    private static TaskKey runKey() {
        return new TaskKey("demo-tenant", "demo-user", RUN_ID);
    }

    private static TaskKey bookingKey() {
        return new TaskKey("demo-tenant", "demo-user", BOOKING_ID);
    }

    private record BookingServices(JdbcTaskStateStore<BookingTask> tasks, BookingService service,
            JdbcAirlineSimulator airline) {
    }

    record Result(String runStatus, String bookingStatus, TaskRunInteraction pendingInteraction, long eventCursor,
            List<TaskRunEvent> events) {
    }

}
