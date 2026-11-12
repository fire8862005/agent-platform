package quick.start.boot.agentplatform.sample.booking;

import java.time.Clock;
import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;
import org.springframework.dao.OptimisticLockingFailureException;
import quick.start.boot.agentplatform.state.*;
import static quick.start.boot.agentplatform.sample.booking.BookingTask.*;

public final class BookingService {

    private final TaskStateStore<BookingTask> store;

    private final AirlineGateway airline;

    private final Clock clock;

    public BookingService(TaskStateStore<BookingTask> store, AirlineGateway airline, Clock clock) {
        this.store = Objects.requireNonNull(store, "store");
        this.airline = Objects.requireNonNull(airline, "airline");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public TaskSnapshot<BookingTask> create(TaskKey key, Constraints constraints) {
        return store.create(key, BookingTask.draft(constraints));
    }

    public TaskSnapshot<BookingTask> amend(TaskKey key, Patch patch) {
        var current = expected(key, patch.expectedVersion());
        editable(current.state());
        return save(key, current, BookingTask.draft(patch.apply(current.state().constraints())));
    }

    public TaskSnapshot<BookingTask> select(TaskKey key, Selection selection) {
        var current = expected(key, selection.expectedVersion());
        editable(current.state());
        var offer = airline.offer(selection.offerId());
        require(offer.offerId().equals(selection.offerId()), "offer identity changed");
        validate(current.state().constraints(), offer);
        return save(key, current, new BookingTask(current.state().constraints(), Phase.QUOTED, offer, null, null));
    }

    /** 只由认证后的服务端确认入口调用，不挂载为模型工具。 */
    public TaskSnapshot<BookingTask> confirm(TaskKey key, long expectedVersion) {
        var current = expected(key, expectedVersion);
        require(current.state().phase() == Phase.QUOTED, "quote required before confirmation");
        validateCurrentOffer(current.state());
        return save(key, current,
                new BookingTask(current.state().constraints(), Phase.CONFIRMED, current.state().offer(), null, null));
    }

    public TaskSnapshot<BookingTask> submit(TaskKey key, long expectedVersion) {
        var current = expected(key, expectedVersion);
        var task = current.state();
        require(task.phase() == Phase.CONFIRMED, "current quote must be confirmed");
        validateCurrentOffer(task);
        // CAS 成功后才允许副作用；崩溃后的重建进程仍能读取同一业务操作键。
        var claimed = save(key, current, new BookingTask(task.constraints(), Phase.SUBMITTING, task.offer(),
                UUID.randomUUID().toString(), null));
        AirlineGateway.Receipt receipt;
        try {
            receipt = Objects.requireNonNull(
                    airline.purchase(new AirlineGateway.Purchase(claimed.state().operationKey(), task.offer())),
                    "receipt");
        }
        catch (RuntimeException unknown) {
            return finish(key, claimed, AirlineGateway.Receipt.unknown());
        }
        // 不捕获本地保存失败；数据库中的 SUBMITTING 需要通过回执查询恢复。
        return finish(key, claimed, receipt);
    }

    public TaskSnapshot<BookingTask> reconcile(TaskKey key) {
        var current = store.load(key);
        if (current.state().phase() != Phase.SUBMITTING && current.state().phase() != Phase.UNCERTAIN)
            return current;
        return finish(key, current, airline.lookup(current.state().operationKey()));
    }

    private TaskSnapshot<BookingTask> finish(TaskKey key, TaskSnapshot<BookingTask> current,
            AirlineGateway.Receipt receipt) {
        Phase phase = switch (receipt.status()) {
            case SUCCEEDED -> Phase.BOOKED;
            case REJECTED -> Phase.REJECTED;
            case PENDING, ABSENT -> Phase.UNCERTAIN;
        };
        var task = current.state();
        return save(key, current,
                new BookingTask(task.constraints(), phase, task.offer(), task.operationKey(), receipt.orderId()));
    }

    private void validateCurrentOffer(BookingTask task) {
        validate(task.constraints(), task.offer());
        require(task.offer().equals(airline.offer(task.offer().offerId())), "quote changed; select and confirm again");
    }

    private void validate(Constraints constraints, Offer offer) {
        require(constraints.trip().equals(offer.trip()), "offer does not match trip");
        require(offer.totalCny().compareTo(constraints.maxTotalCny()) <= 0, "offer exceeds total budget");
        require(!offer.trip().date().isBefore(LocalDate.now(clock)), "departure date is in the past");
        require(clock.instant().isBefore(offer.expiresAt()), "quote expired");
    }

    private void editable(BookingTask task) {
        require(task.operationKey() == null, "submitted task cannot be amended or requoted");
    }

    private TaskSnapshot<BookingTask> expected(TaskKey key, long version) {
        var current = store.load(key);
        if (current.version() != version)
            throw new OptimisticLockingFailureException("task version changed; reload and confirm again");
        return current;
    }

    private TaskSnapshot<BookingTask> save(TaskKey key, TaskSnapshot<BookingTask> current, BookingTask next) {
        return store.save(key, new StateUpdate<>(current.version(), next));
    }

}
