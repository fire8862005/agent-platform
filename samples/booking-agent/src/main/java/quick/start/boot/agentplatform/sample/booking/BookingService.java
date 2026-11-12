package quick.start.boot.agentplatform.sample.booking;

import java.time.Clock;
import java.time.LocalDate;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Objects;
import quick.start.boot.agentplatform.state.*;
import quick.start.boot.agentplatform.state.operation.*;
import static quick.start.boot.agentplatform.sample.booking.BookingTask.*;

/** 保留订票领域校验；确认、版本门控、下游调用键及回执恢复由框架执行器处理。 */
public final class BookingService {

    private final TaskStateStore<BookingTask> store;

    private final AirlineGateway airline;

    private final Clock clock;

    private final TaskStateTransitions<BookingTask> transitions;

    private final TaskStatePatchExecutor<BookingTask, Patch> amendments;

    private final TaskStatePatchCoordinator<BookingTask, Patch> reviewedAmendments;

    private final TaskOperationExecutor<BookingTask, Offer> operations;

    public BookingService(TaskStateStore<BookingTask> store, AirlineGateway airline, Clock clock) {
        this.store = Objects.requireNonNull(store, "store");
        this.airline = Objects.requireNonNull(airline, "airline");
        this.clock = Objects.requireNonNull(clock, "clock");
        transitions = new TaskStateTransitions<>(store);
        amendments = new TaskStatePatchExecutor<>(store, this::applyAmendment);
        reviewedAmendments = new TaskStatePatchCoordinator<>(store, this::reviewAmendment);
        var adapter = TaskOperationAdapter.of(BookingTask::operation,
                (task, operation) -> new BookingTask(task.constraints(), operation),
                (task, offer) -> validateOffer(task.constraints(), offer));
        OperationGateway<Offer> gateway = OperationGateway.of(command -> {
            var receipt = airline.purchase(new AirlineGateway.Purchase(command.operationKey(), command.proposal()));
            return toOperationReceipt(receipt);
        }, key -> toOperationReceipt(airline.lookup(key)));
        operations = new TaskOperationExecutor<>(new TaskOperationExecutor.Dependencies<>(store, adapter, gateway,
                clock, java.time.Duration.ofMinutes(5)));
    }

    public TaskSnapshot<BookingTask> create(TaskKey key, Constraints constraints) {
        return store.create(key, BookingTask.draft(constraints));
    }

    public TaskSnapshot<BookingTask> amend(TaskKey key, Patch patch) {
        return amendments.apply(key, new TaskStatePatch<>(patch.expectedVersion(), patch));
    }

    public TaskStatePatchResult<BookingTask> amend(TaskKey key, TaskSnapshot<BookingTask> observed, Patch patch) {
        return reviewedAmendments.apply(key, observed, new TaskStatePatch<>(patch.expectedVersion(), patch));
    }

    public TaskStatePatchReviewer<BookingTask, ConstraintPatch> amendmentReviewer() {
        return (observed, current, changes) -> {
            if (changes.date() == null && changes.origin() == null && changes.destination() == null
                    && changes.maxTotalCny() == null)
                return new TaskStatePatchResolution.ClarificationRequired<>(
                        java.util.List.of("请说明要调整的日期、出发地、目的地或总预算。"));
            return reviewAmendment(observed, current, new Patch(observed.version(), changes.date(), changes.origin(),
                    changes.destination(), changes.maxTotalCny()));
        };
    }

    private BookingTask applyAmendment(BookingTask current, Patch patch) {
        var phase = current.phase();
        require(phase == Phase.DRAFT || phase == Phase.QUOTED || phase == Phase.CONFIRMED,
                "submitted task cannot be amended");
        return BookingTask.draft(patch.apply(current.constraints()));
    }

    private TaskStatePatchResolution<BookingTask> reviewAmendment(TaskSnapshot<BookingTask> observed,
            TaskSnapshot<BookingTask> current, Patch patch) {
        if (!isEditable(current.state().phase()))
            return new TaskStatePatchResolution.Rejected<>("submitted task cannot be amended");
        try {
            patch.apply(observed.state().constraints());
            var conflicts = conflictingFields(observed.state().constraints(), current.state().constraints(), patch);
            if (!conflicts.isEmpty())
                return new TaskStatePatchResolution.Conflict<>(conflicts,
                        "one or more patched fields changed after they were observed");
            var merged = BookingTask.draft(patch.apply(current.state().constraints()));
            if (current.version() == observed.version())
                return new TaskStatePatchResolution.Apply<>(merged);
            return new TaskStatePatchResolution.Rebase<>(merged, "patched fields did not change after observation");
        }
        catch (IllegalArgumentException | ArithmeticException invalidPatch) {
            return new TaskStatePatchResolution.Rejected<>(invalidPatch.getMessage());
        }
    }

    private ArrayList<String> conflictingFields(Constraints observed, Constraints current, Patch patch) {
        var fields = new ArrayList<String>();
        addTripConflicts(fields, observed.trip(), current.trip(), patch);
        addBudgetConflict(fields, observed.maxTotalCny(), current.maxTotalCny(), patch);
        return fields;
    }

    private void addTripConflicts(ArrayList<String> fields, Trip observed, Trip current, Patch patch) {
        if (patch.date() != null && !observed.date().equals(current.date()))
            fields.add("trip.date");
        if (patch.origin() != null && !observed.origin().equals(current.origin()))
            fields.add("trip.origin");
        if (patch.destination() != null && !observed.destination().equals(current.destination()))
            fields.add("trip.destination");
    }

    private void addBudgetConflict(ArrayList<String> fields, BigDecimal observed, BigDecimal current, Patch patch) {
        if (patch.maxTotalCny() != null && !observed.equals(current))
            fields.add("constraints.maxTotalCny");
    }

    private boolean isEditable(Phase phase) {
        return phase == Phase.DRAFT || phase == Phase.QUOTED || phase == Phase.CONFIRMED;
    }

    public TaskSnapshot<BookingTask> select(TaskKey key, Selection selection) {
        var current = transitions.expected(key, selection.expectedVersion());
        var phase = current.state().phase();
        require(phase == Phase.DRAFT || phase == Phase.QUOTED || phase == Phase.CONFIRMED,
                "submitted task cannot be requoted");
        var offer = airline.offer(selection.offerId());
        require(offer.offerId().equals(selection.offerId()), "offer identity changed");
        validateOffer(current.state().constraints(), offer);
        return store.save(key, new StateUpdate<>(current.version(),
                new BookingTask(current.state().constraints(), TaskOperation.proposed(offer))));
    }

    /** 只由已认证的服务端确认入口调用，不挂载为模型工具。 */
    public TaskSnapshot<BookingTask> confirm(TaskKey key, long expectedVersion) {
        return operations.confirm(key, expectedVersion);
    }

    public TaskSnapshot<BookingTask> submit(TaskKey key, long expectedVersion) {
        return operations.execute(key, expectedVersion);
    }

    public TaskSnapshot<BookingTask> reconcile(TaskKey key) {
        return operations.reconcile(key);
    }

    private void validateOffer(Constraints constraints, Offer offer) {
        require(constraints.trip().equals(offer.trip()), "offer does not match trip");
        require(offer.totalCny().compareTo(constraints.maxTotalCny()) <= 0, "offer exceeds total budget");
        require(!offer.trip().date().isBefore(LocalDate.now(clock)), "departure date is in the past");
        require(clock.instant().isBefore(offer.expiresAt()), "quote expired");
        require(offer.equals(airline.offer(offer.offerId())), "quote changed; select and confirm again");
    }

    private static OperationReceipt toOperationReceipt(AirlineGateway.Receipt receipt) {
        return new OperationReceipt(OperationReceipt.Status.valueOf(receipt.status().name()), receipt.orderId());
    }

}
