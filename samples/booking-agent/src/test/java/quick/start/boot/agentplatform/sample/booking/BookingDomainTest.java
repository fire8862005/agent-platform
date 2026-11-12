package quick.start.boot.agentplatform.sample.booking;

import java.math.BigDecimal;
import java.time.Instant;
import quick.start.boot.agentplatform.state.operation.TaskOperation;
import quick.start.boot.agentplatform.state.operation.OperationApproval;
import org.junit.jupiter.api.Test;
import static quick.start.boot.agentplatform.sample.booking.BookingTask.*;
import static quick.start.boot.agentplatform.sample.booking.BookingServiceTest.*;
import static org.assertj.core.api.Assertions.*;

class BookingDomainTest {

    @Test
    void partialEditsPreserveEveryUnchangedConstraint() {
        assertThat(new Patch(0, null, null, null, new BigDecimal("2000")).apply(CONSTRAINTS))
            .isEqualTo(new Constraints(TRIP, new BigDecimal("2000.00")));
        assertThat(new Patch(0, null, "CAN", null, null).apply(CONSTRAINTS))
            .isEqualTo(new Constraints(new Trip(TRIP.date(), "CAN", "PEK"), CONSTRAINTS.maxTotalCny()));
        assertThat(new Patch(0, null, null, "CAN", null).apply(CONSTRAINTS))
            .isEqualTo(new Constraints(new Trip(TRIP.date(), "SHA", "CAN"), CONSTRAINTS.maxTotalCny()));
    }

    @Test
    void invalidInputCannotCreateRecoverableDomainState() {
        assertThatThrownBy(() -> new Constraints(TRIP, new BigDecimal("0")))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Constraints(TRIP, new BigDecimal("1.001")))
            .isInstanceOf(ArithmeticException.class);
        assertThatThrownBy(() -> new Trip(TRIP.date(), "SHA", "SHA")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Trip(TRIP.date(), "x".repeat(129), "PEK"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TaskOperation<>(TaskOperation.Phase.CONFIRMED, OFFER, null, null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TaskOperation<>(TaskOperation.Phase.SUBMITTING, OFFER,
                new OperationApproval(1, Instant.parse("2030-01-01T00:00:00Z")), null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TaskOperation<>(TaskOperation.Phase.SUCCEEDED, OFFER,
                new OperationApproval(1, Instant.parse("2030-01-01T00:00:00Z")),
                new TaskOperation.Execution("key", null)))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TaskOperation.Execution("", null)).isInstanceOf(IllegalArgumentException.class);
    }

}
