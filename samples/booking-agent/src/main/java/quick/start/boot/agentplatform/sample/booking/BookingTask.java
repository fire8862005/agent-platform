package quick.start.boot.agentplatform.sample.booking;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;
import quick.start.boot.agentplatform.state.operation.TaskOperation;

/** 领域状态独立于聊天窗口；金额表示单次订单人民币总价。 */
public record BookingTask(Constraints constraints, TaskOperation<Offer> operation) {
    public enum Phase {

        DRAFT, QUOTED, CONFIRMED, SUBMITTING, UNCERTAIN, BOOKED, REJECTED

    }

    public BookingTask {
        Objects.requireNonNull(constraints, "constraints");
        if (operation != null)
            Objects.requireNonNull(operation.proposal(), "offer");
    }

    public static BookingTask draft(Constraints constraints) {
        return new BookingTask(constraints, null);
    }

    public Phase phase() {
        if (operation == null)
            return Phase.DRAFT;
        return switch (operation.phase()) {
            case PROPOSED -> Phase.QUOTED;
            case CONFIRMED -> Phase.CONFIRMED;
            case SUBMITTING -> Phase.SUBMITTING;
            case UNCERTAIN -> Phase.UNCERTAIN;
            case SUCCEEDED -> Phase.BOOKED;
            case REJECTED -> Phase.REJECTED;
        };
    }

    public Offer offer() {
        return operation == null ? null : operation.proposal();
    }

    public String operationKey() {
        return operation == null || operation.execution() == null ? null : operation.execution().operationKey();
    }

    public String orderId() {
        return operation == null || operation.execution() == null ? null : operation.execution().resultId();
    }

    public record Trip(LocalDate date, String origin, String destination) {
        public Trip {
            Objects.requireNonNull(date, "date");
            origin = text(origin);
            destination = text(destination);
            require(!origin.equals(destination), "origin equals destination");
        }
    }

    public record Constraints(Trip trip, BigDecimal maxTotalCny) {
        public Constraints {
            Objects.requireNonNull(trip, "trip");
            maxTotalCny = money(maxTotalCny);
        }
    }

    public record Offer(String offerId, Trip trip, BigDecimal totalCny, Instant expiresAt) {
        public Offer {
            offerId = text(offerId);
            Objects.requireNonNull(trip, "trip");
            totalCny = money(totalCny);
            Objects.requireNonNull(expiresAt, "expiresAt");
        }
    }

    /** null 表示保留原字段；不从模糊自然语言推测缺失值。 */
    public record Patch(long expectedVersion, LocalDate date, String origin, String destination,
            BigDecimal maxTotalCny) {
        public Constraints apply(Constraints previous) {
            require(date != null || origin != null || destination != null || maxTotalCny != null, "empty patch");
            Trip old = previous.trip();
            return new Constraints(
                    new Trip(date == null ? old.date() : date, origin == null ? old.origin() : origin,
                            destination == null ? old.destination() : destination),
                    maxTotalCny == null ? previous.maxTotalCny() : maxTotalCny);
        }
    }

    /** 经业务提议校验后的约束变更；版本只从服务端观察快照绑定。 */
    public record ConstraintPatch(LocalDate date, String origin, String destination, BigDecimal maxTotalCny) {
    }

    public record Selection(long expectedVersion, String offerId) {
    }

    private static BigDecimal money(BigDecimal value) {
        Objects.requireNonNull(value, "money");
        require(value.signum() > 0, "money must be positive");
        return value.setScale(2, RoundingMode.UNNECESSARY);
    }

    private static String text(String value) {
        Objects.requireNonNull(value, "text");
        require(!value.isBlank() && value.length() <= 128, "invalid text");
        return value;
    }

    static void require(boolean valid, String reason) {
        if (!valid)
            throw new IllegalArgumentException(reason);
    }
}
