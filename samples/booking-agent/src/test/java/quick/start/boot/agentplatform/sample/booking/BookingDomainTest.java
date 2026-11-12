package quick.start.boot.agentplatform.sample.booking;

import java.math.BigDecimal;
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
        assertThatThrownBy(() -> new BookingTask(CONSTRAINTS, Phase.CONFIRMED, null, null, null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new BookingTask(CONSTRAINTS, Phase.SUBMITTING, OFFER, null, null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new BookingTask(CONSTRAINTS, Phase.BOOKED, OFFER, "key", null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new BookingTask(CONSTRAINTS, Phase.SUBMITTING, OFFER, "", null))
            .isInstanceOf(IllegalArgumentException.class);
    }

}
