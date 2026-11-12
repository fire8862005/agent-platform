package quick.start.boot.agentplatform.sample.booking;

import java.nio.file.Path;
import java.util.concurrent.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import quick.start.boot.agentplatform.state.*;
import static quick.start.boot.agentplatform.sample.booking.BookingServiceTest.*;
import static quick.start.boot.agentplatform.sample.booking.BookingTask.*;
import static org.assertj.core.api.Assertions.*;

class BookingRecoveryTest {

    @TempDir
    Path directory;

    @Test
    void lostResponseIsReconciledFromIndependentPersistentAirlineAfterRestart() {
        var store = store();
        var airline = airline();
        airline.publish(OFFER);
        var lostResponse = new AirlineGateway() {
            public Offer offer(String id) {
                return airline.offer(id);
            }

            public Receipt purchase(Purchase command) {
                airline.purchase(command);
                throw new IllegalStateException("connection lost");
            }

            public Receipt lookup(String id) {
                return airline.lookup(id);
            }
        };
        var service = new BookingService(store, lostResponse, CLOCK);
        var result = service.submit(KEY, confirmed(service).version());
        assertThat(result.state().phase()).isEqualTo(Phase.UNCERTAIN);
        var restarted = new BookingService(store(), airline(), CLOCK);
        var recovered = restarted.reconcile(KEY);
        assertThat(recovered.state().phase()).isEqualTo(Phase.BOOKED);
        assertThat(recovered.state().operationKey()).isEqualTo(result.state().operationKey());
        assertThat(restarted.reconcile(KEY)).isEqualTo(recovered);
        assertThat(orderCount()).isEqualTo(1);
    }

    @Test
    void externalSuccessAndLocalSaveFailureLeaveRecoverableSubmittingState() {
        var store = store();
        var airline = airline();
        airline.publish(OFFER);
        var failing = new TaskStateStore<BookingTask>() {
            public TaskSnapshot<BookingTask> create(TaskKey key, BookingTask state) {
                return store.create(key, state);
            }

            public TaskSnapshot<BookingTask> load(TaskKey key) {
                return store.load(key);
            }

            public TaskSnapshot<BookingTask> save(TaskKey key, StateUpdate<BookingTask> update) {
                if (update.state().phase() == Phase.BOOKED)
                    throw new IllegalStateException("local write unavailable");
                return store.save(key, update);
            }
        };
        var service = new BookingService(failing, airline, CLOCK);
        var current = confirmed(service);
        assertThatThrownBy(() -> service.submit(KEY, current.version())).hasMessage("local write unavailable");
        assertThat(store.load(KEY).state().phase()).isEqualTo(Phase.SUBMITTING);
        assertThat(new BookingService(store(), airline(), CLOCK).reconcile(KEY).state().phase())
            .isEqualTo(Phase.BOOKED);
        assertThat(orderCount()).isEqualTo(1);
    }

    @Test
    void downstreamIdempotencySurvivesConcurrencyAndRejectsDifferentPayload() throws Exception {
        var airline = airline();
        airline.publish(OFFER);
        var command = new AirlineGateway.Purchase("fixed-operation", OFFER);
        try (var pool = Executors.newFixedThreadPool(4)) {
            var futures = java.util.stream.IntStream.range(0, 8)
                .mapToObj(i -> pool.submit(() -> airline.purchase(command)))
                .toList();
            String orderId = futures.getFirst().get().orderId();
            for (var future : futures)
                assertThat(future.get().orderId()).isEqualTo(orderId);
        }
        assertThat(airline().purchase(command).status()).isEqualTo(AirlineGateway.Status.SUCCEEDED);
        Offer altered = new Offer(OFFER.offerId(), TRIP, new java.math.BigDecimal("1700"), OFFER.expiresAt());
        assertThatThrownBy(() -> airline.purchase(new AirlineGateway.Purchase(command.operationKey(), altered)))
            .isInstanceOf(IllegalArgumentException.class);
        assertThat(orderCount()).isEqualTo(1);
        assertThat(airline.lookup("unknown").status()).isEqualTo(AirlineGateway.Status.ABSENT);
    }

    @Test
    void rejectionAndPendingHaveDistinctPersistentOutcomes() {
        for (var status : java.util.List.of(AirlineGateway.Status.REJECTED, AirlineGateway.Status.PENDING)) {
            var key = new TaskKey("tenant", "user", status.name());
            var gateway = new AirlineGateway() {
                public Offer offer(String id) {
                    return OFFER;
                }

                public Receipt purchase(Purchase command) {
                    return new Receipt(status, null);
                }

                public Receipt lookup(String id) {
                    return new Receipt(status, null);
                }
            };
            var service = new BookingService(store(), gateway, CLOCK);
            var initial = service.create(key, CONSTRAINTS);
            var quote = service.select(key, new Selection(initial.version(), OFFER.offerId()));
            var confirmed = service.confirm(key, quote.version());
            var result = service.submit(key, confirmed.version());
            assertThat(result.state().phase())
                .isEqualTo(status == AirlineGateway.Status.REJECTED ? Phase.REJECTED : Phase.UNCERTAIN);
            assertThat(service.reconcile(key).state().orderId()).isNull();
        }
    }

    private TaskSnapshot<BookingTask> confirmed(BookingService service) {
        var initial = service.create(KEY, CONSTRAINTS);
        var quote = service.select(KEY, new Selection(initial.version(), OFFER.offerId()));
        return service.confirm(KEY, quote.version());
    }

    private TaskStateStore<BookingTask> store() {
        return new JdbcTaskStateStore<>(database("tasks", "task-state-schema.sql"),
                new ObjectMapper().findAndRegisterModules(), BookingTask.class);
    }

    private JdbcAirlineSimulator airline() {
        return new JdbcAirlineSimulator(database("airline", "airline-schema.sql"), CLOCK);
    }

    private int orderCount() {
        return database("airline", "airline-schema.sql").queryForObject("SELECT COUNT(*) FROM AIRLINE_ORDER",
                Integer.class);
    }

    private JdbcTemplate database(String name, String schema) {
        var source = new JdbcDataSource();
        source.setURL("jdbc:h2:file:" + directory.resolve(name).toAbsolutePath());
        new ResourceDatabasePopulator(new ClassPathResource(schema)).execute(source);
        return new JdbcTemplate(source);
    }

}
