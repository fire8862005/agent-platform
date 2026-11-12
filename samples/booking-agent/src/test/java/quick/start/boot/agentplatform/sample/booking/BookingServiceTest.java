package quick.start.boot.agentplatform.sample.booking;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.*;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.dao.OptimisticLockingFailureException;
import quick.start.boot.agentplatform.state.*;
import static quick.start.boot.agentplatform.sample.booking.BookingTask.*;
import static org.assertj.core.api.Assertions.*;

class BookingServiceTest {

    @TempDir
    Path directory;
    static final Clock CLOCK = Clock.fixed(Instant.parse("2030-01-01T00:00:00Z"), ZoneOffset.UTC);
    static final Trip TRIP = new Trip(LocalDate.of(2030, 2, 1), "SHA", "PEK");
    static final Constraints CONSTRAINTS = new Constraints(TRIP, new BigDecimal("1800.00"));
    static final Offer OFFER = new Offer("flight-1", TRIP, new BigDecimal("1600.00"), CLOCK.instant().plusSeconds(600));
    static final TaskKey KEY = new TaskKey("tenant-a", "user-a", "trip-1");

    @Test
    void datePatchPreservesBudgetAndRouteAndRevokesConfirmation() {
        var store = store();
        var service = new BookingService(store, gateway(OFFER), CLOCK);
        var confirmed = confirmed(service);
        var changed = service.amend(KEY, new Patch(confirmed.version(), TRIP.date().plusDays(1), null, null, null));
        assertThat(changed.state().constraints())
            .isEqualTo(new Constraints(new Trip(TRIP.date().plusDays(1), "SHA", "PEK"), CONSTRAINTS.maxTotalCny()));
        assertThat(changed.state().phase()).isEqualTo(Phase.DRAFT);
        assertThatThrownBy(() -> service.submit(KEY, confirmed.version()))
            .isInstanceOf(OptimisticLockingFailureException.class);
        assertThatThrownBy(() -> service.confirm(KEY, changed.version())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.amend(KEY, new Patch(changed.version(), null, "", null, null)))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.amend(KEY, new Patch(changed.version(), null, null, null, null)))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void staleDisjointConstraintUpdateIsExplicitlyRebased() {
        var store = store();
        var service = new BookingService(store, gateway(OFFER), CLOCK);
        var observed = service.create(KEY, CONSTRAINTS);
        applied(service.amend(KEY, observed,
                new Patch(observed.version(), null, null, null, new BigDecimal("1700.00"))));

        var result = service.amend(KEY, observed, new Patch(observed.version(), null, null, "CAN", null));

        assertThat(result).isInstanceOf(TaskStatePatchResult.Applied.class);
        var applied = (TaskStatePatchResult.Applied<BookingTask>) result;
        assertThat(applied.rebaseReason()).isPresent();
        assertThat(applied.snapshot().state().constraints())
            .isEqualTo(new Constraints(new Trip(TRIP.date(), "SHA", "CAN"), new BigDecimal("1700.00")));
    }

    @Test
    void staleOverlappingConstraintUpdateReturnsConflictWithoutOverwritingCurrentValue() {
        var store = store();
        var service = new BookingService(store, gateway(OFFER), CLOCK);
        var observed = service.create(KEY, CONSTRAINTS);
        applied(service.amend(KEY, observed, new Patch(observed.version(), null, null, "CAN", null)));

        var result = service.amend(KEY, observed, new Patch(observed.version(), null, null, "YVR", null));

        assertThat(result).isEqualTo(new TaskStatePatchResult.Conflict<>(store.load(KEY), List.of("trip.destination"),
                "one or more patched fields changed after they were observed"));
        assertThat(store.load(KEY).state().constraints().trip().destination()).isEqualTo("CAN");
    }

    @Test
    void detectsOverlapForEverySupportedConstraintField() {
        var store = store();
        var service = new BookingService(store, gateway(OFFER), CLOCK);
        var cases = List.of(
                new ConflictScenario("date", new Patch(0, TRIP.date().plusDays(1), null, null, null),
                        new Patch(0, TRIP.date().plusDays(2), null, null, null), "trip.date"),
                new ConflictScenario("origin", new Patch(0, null, "SFO", null, null),
                        new Patch(0, null, "LAX", null, null), "trip.origin"),
                new ConflictScenario("destination", new Patch(0, null, null, "CAN", null),
                        new Patch(0, null, null, "YVR", null), "trip.destination"),
                new ConflictScenario("budget", new Patch(0, null, null, null, new BigDecimal("1700.00")),
                        new Patch(0, null, null, null, new BigDecimal("1600.00")), "constraints.maxTotalCny"));

        for (var scenario : cases) {
            var key = new TaskKey(KEY.tenant(), KEY.subject(), scenario.taskId());
            var observed = service.create(key, CONSTRAINTS);
            applied(service.amend(key, observed, withVersion(scenario.concurrentChange(), observed.version())));

            var result = service.amend(key, observed, withVersion(scenario.requestedChange(), observed.version()));

            assertThat(result).isInstanceOf(TaskStatePatchResult.Conflict.class);
            var conflict = (TaskStatePatchResult.Conflict<BookingTask>) result;
            assertThat(conflict.fields()).containsExactly(scenario.field());
        }
    }

    @Test
    void malformedOrSubmittedAmendmentsReturnStructuredRejection() {
        var store = store();
        var service = new BookingService(store, gateway(OFFER), CLOCK);
        var observed = service.create(KEY, CONSTRAINTS);
        var malformed = service.amend(KEY, observed, new Patch(observed.version(), null, null, null, null));
        assertThat(malformed).isEqualTo(new TaskStatePatchResult.Rejected<>(observed, "empty patch"));

        var quote = service.select(KEY, new Selection(observed.version(), OFFER.offerId()));
        var confirmed = service.confirm(KEY, quote.version());
        service.submit(KEY, confirmed.version());
        var beforeRejectedAmendment = store.load(KEY);
        var rejected = service.amend(KEY, observed, new Patch(observed.version(), null, null, "CAN", null));

        assertThat(rejected).isEqualTo(
                new TaskStatePatchResult.Rejected<>(beforeRejectedAmendment, "submitted task cannot be amended"));
        assertThat(store.load(KEY)).isEqualTo(beforeRejectedAmendment);
    }

    @Test
    void quoteAndConfirmationCanBeAmendedAndAreClearedByThePatch() {
        var store = store();
        var service = new BookingService(store, gateway(OFFER), CLOCK);
        var initial = service.create(KEY, CONSTRAINTS);
        var quote = service.select(KEY, new Selection(initial.version(), OFFER.offerId()));

        var fromQuote = applied(
                service.amend(KEY, quote, new Patch(quote.version(), null, null, null, new BigDecimal("1700.00"))));

        assertThat(fromQuote.state().phase()).isEqualTo(Phase.DRAFT);
        var nextQuote = service.select(KEY, new Selection(fromQuote.version(), OFFER.offerId()));
        var confirmed = service.confirm(KEY, nextQuote.version());

        var fromConfirmation = applied(service.amend(KEY, confirmed,
                new Patch(confirmed.version(), TRIP.date().plusDays(1), null, null, null)));

        assertThat(fromConfirmation.state().phase()).isEqualTo(Phase.DRAFT);
        assertThat(fromConfirmation.state().constraints().trip().date()).isEqualTo(TRIP.date().plusDays(1));
    }

    private Patch withVersion(Patch patch, long version) {
        return new Patch(version, patch.date(), patch.origin(), patch.destination(), patch.maxTotalCny());
    }

    private TaskSnapshot<BookingTask> applied(TaskStatePatchResult<BookingTask> result) {
        assertThat(result).isInstanceOf(TaskStatePatchResult.Applied.class);
        return ((TaskStatePatchResult.Applied<BookingTask>) result).snapshot();
    }

    @Test
    void rejectsWrongBudgetRouteDateOrExpiredOfferBeforeAnyPurchase() {
        var store = store();
        var purchases = new AtomicInteger();
        for (Offer invalid : List.of(new Offer("expensive", TRIP, new BigDecimal("1800.01"), OFFER.expiresAt()),
                new Offer("wrong-route", new Trip(TRIP.date(), "SHA", "CAN"), OFFER.totalCny(), OFFER.expiresAt()),
                new Offer("wrong-date", new Trip(TRIP.date().plusDays(1), "SHA", "PEK"), OFFER.totalCny(),
                        OFFER.expiresAt()),
                new Offer("expired", TRIP, OFFER.totalCny(), CLOCK.instant()))) {
            var gateway = new AirlineGateway() {
                public Offer offer(String id) {
                    return invalid;
                }

                public Receipt purchase(Purchase command) {
                    purchases.incrementAndGet();
                    return Receipt.unknown();
                }

                public Receipt lookup(String id) {
                    return Receipt.unknown();
                }
            };
            var service = new BookingService(store, gateway, CLOCK);
            var initial = service.create(KEY, CONSTRAINTS);
            assertThatThrownBy(() -> service.select(KEY, new Selection(initial.version(), invalid.offerId())))
                .isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(purchases).hasValue(0);
    }

    @Test
    void changedQuoteAndExpiredConfirmationAreRejectedAtExecutionTime() {
        var store = store();
        var service = new BookingService(store, gateway(OFFER), CLOCK);
        var state = confirmed(service);
        var expired = new BookingService(store, gateway(OFFER), Clock.offset(CLOCK, Duration.ofSeconds(600)));
        assertThatThrownBy(() -> expired.submit(KEY, state.version())).isInstanceOf(IllegalArgumentException.class);
        Offer changed = new Offer(OFFER.offerId(), TRIP, new BigDecimal("1700.00"), OFFER.expiresAt());
        assertThatThrownBy(() -> new BookingService(store, gateway(changed), CLOCK).submit(KEY, state.version()))
            .isInstanceOf(IllegalArgumentException.class);
        assertThat(store.load(KEY).state().phase()).isEqualTo(Phase.CONFIRMED);
    }

    @Test
    void onlyOneConcurrentSubmitReachesTheAirline() throws Exception {
        var store = store();
        var purchases = new AtomicInteger();
        var gateway = new AirlineGateway() {
            public Offer offer(String id) {
                return OFFER;
            }

            public Receipt purchase(Purchase c) {
                purchases.incrementAndGet();
                return new Receipt(Status.SUCCEEDED, "order-1");
            }

            public Receipt lookup(String id) {
                return Receipt.unknown();
            }
        };
        var service = new BookingService(store, gateway, CLOCK);
        var state = confirmed(service);
        try (var pool = Executors.newFixedThreadPool(8)) {
            var futures = java.util.stream.IntStream.range(0, 8).mapToObj(index -> pool.submit(() -> {
                try {
                    service.submit(KEY, state.version());
                    return true;
                }
                catch (OptimisticLockingFailureException | IllegalArgumentException conflict) {
                    return false;
                }
            })).toList();
            int winners = 0;
            for (var future : futures)
                if (future.get())
                    winners++;
            assertThat(winners).isEqualTo(1);
        }
        assertThat(purchases).hasValue(1);
        assertThat(store.load(KEY).state().phase()).isEqualTo(Phase.BOOKED);
    }

    @Test
    void unknownResponseNeverBecomesSuccessAndCannotBeAmendedOrResubmitted() {
        var store = store();
        var service = new BookingService(store, gateway(OFFER), CLOCK);
        var state = service.submit(KEY, confirmed(service).version());
        assertThat(state.state().phase()).isEqualTo(Phase.UNCERTAIN);
        assertThat(state.state().orderId()).isNull();
        assertThat(service.reconcile(KEY).state().phase()).isEqualTo(Phase.UNCERTAIN);
        assertThatThrownBy(() -> service.submit(KEY, store.load(KEY).version()))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.amend(KEY,
                new Patch(store.load(KEY).version(), TRIP.date().plusDays(1), null, null, null)))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void missingOrForeignTaskCannotBeSubmitted() {
        var service = new BookingService(store(), gateway(OFFER), CLOCK);
        var state = confirmed(service);
        for (TaskKey foreign : List.of(new TaskKey("other", "user-a", "trip-1"),
                new TaskKey("tenant-a", "other", "trip-1"), new TaskKey("tenant-a", "user-a", "other"))) {
            assertThatThrownBy(() -> service.submit(foreign, state.version()))
                .isInstanceOf(org.springframework.dao.EmptyResultDataAccessException.class);
        }
    }

    @Test
    void exactTotalBudgetIsAllowedAndPastDepartureIsRejected() {
        var exact = new Offer(OFFER.offerId(), TRIP, CONSTRAINTS.maxTotalCny(), OFFER.expiresAt());
        var store = store();
        var service = new BookingService(store, gateway(exact), CLOCK);
        var initial = service.create(KEY, CONSTRAINTS);
        var quote = service.select(KEY, new Selection(initial.version(), exact.offerId()));
        var confirmation = service.confirm(KEY, quote.version());
        assertThat(service.submit(KEY, confirmation.version()).state().phase()).isEqualTo(Phase.UNCERTAIN);
        var yesterday = new Trip(LocalDate.now(CLOCK).minusDays(1), "SHA", "PEK");
        var past = new Offer("past", yesterday, OFFER.totalCny(), OFFER.expiresAt());
        var pastService = new BookingService(store, gateway(past), CLOCK);
        var pastKey = new TaskKey("tenant-a", "user-a", "past");
        var pastState = pastService.create(pastKey, new Constraints(yesterday, CONSTRAINTS.maxTotalCny()));
        assertThatThrownBy(() -> pastService.select(pastKey, new Selection(pastState.version(), past.offerId())))
            .hasMessageContaining("past");
    }

    TaskSnapshot<BookingTask> confirmed(BookingService service) {
        var initial = service.create(KEY, CONSTRAINTS);
        var quote = service.select(KEY, new Selection(initial.version(), OFFER.offerId()));
        return service.confirm(KEY, quote.version());
    }

    TaskStateStore<BookingTask> store() {
        var source = new JdbcDataSource();
        source.setURL("jdbc:h2:file:" + directory.resolve("tasks").toAbsolutePath());
        new ResourceDatabasePopulator(new ClassPathResource("task-state-schema.sql")).execute(source);
        return new JdbcTaskStateStore<>(new JdbcTemplate(source), new ObjectMapper().findAndRegisterModules(),
                BookingTask.class);
    }

    static AirlineGateway gateway(Offer offer) {
        return new AirlineGateway() {
            public Offer offer(String id) {
                return offer;
            }

            public Receipt purchase(Purchase command) {
                return Receipt.unknown();
            }

            public Receipt lookup(String id) {
                return Receipt.unknown();
            }
        };
    }

    private record ConflictScenario(String taskId, Patch concurrentChange, Patch requestedChange, String field) {
    }

}
