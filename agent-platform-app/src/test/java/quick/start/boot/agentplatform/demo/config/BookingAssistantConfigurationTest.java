package quick.start.boot.agentplatform.demo.config;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;

class BookingAssistantConfigurationTest {

    @Test
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named = "MDS_STORAGE_PG_TEST", matches = "true")
    void postgresPersistsTaskStateAndIdempotentAirlineOperations() {
        var configuration = new BookingAssistantConfiguration();
        String prefix = System.getenv("AGENT_PG_TEST_SCHEMA");
        if (prefix == null || !prefix.matches("agent_test_[a-f0-9]{8}"))
            throw new IllegalArgumentException("Dedicated test schema required");
        String url = System.getenv("AGENT_PG_TEST_URL");
        String username = System.getenv("AGENT_PG_TEST_USER");
        String password = System.getenv("AGENT_PG_TEST_PASSWORD");
        try (var tasks = configuration.bookingDataSource(url, username, password, prefix + "_task");
                var airline = configuration.airlineDataSource(url, username, password, prefix + "_booking")) {
            var gateway = configuration.bookingAirlineGateway(new JdbcTemplate(airline));
            var clock = java.time.Clock.systemUTC();
            var offer = new quick.start.boot.agentplatform.sample.booking.BookingTask.Offer("pg-flight",
                    new quick.start.boot.agentplatform.sample.booking.BookingTask.Trip(
                            java.time.LocalDate.now().plusDays(1), "SHA", "PEK"),
                    new java.math.BigDecimal("100.00"), clock.instant().plusSeconds(600));
            gateway.publish(offer);
            gateway.publish(offer);
            assertThat(gateway.offer(offer.offerId())).isEqualTo(offer);
            var purchase = new quick.start.boot.agentplatform.sample.booking.AirlineGateway.Purchase("pg-order", offer);
            assertThat(gateway.purchase(purchase)).isEqualTo(gateway.purchase(purchase));
            new JdbcTemplate(tasks).update("INSERT INTO AGENT_TASK_STATE VALUES ('pg', 'alice', 'task', 1, '{}')");
        }
        try (var tasks = configuration.bookingDataSource(url, username, password, prefix + "_task")) {
            assertThat(new JdbcTemplate(tasks)
                .queryForObject("SELECT revision FROM AGENT_TASK_STATE WHERE tenant_id = 'pg'", Long.class))
                .isEqualTo(1);
        }
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named = "MDS_STORAGE_PG_TEST", matches = "true")
    void concurrentPostgresPurchasesReturnOneReceipt() throws Exception {
        var configuration = new BookingAssistantConfiguration();
        String prefix = System.getenv("AGENT_PG_TEST_SCHEMA");
        if (prefix == null || !prefix.matches("agent_test_[a-f0-9]{8}"))
            throw new IllegalArgumentException("Dedicated test schema required");
        try (var source = configuration.airlineDataSource(System.getenv("AGENT_PG_TEST_URL"),
                System.getenv("AGENT_PG_TEST_USER"), System.getenv("AGENT_PG_TEST_PASSWORD"), prefix + "_booking")) {
            source.setMaximumPoolSize(5);
            var gateway = configuration.bookingAirlineGateway(new JdbcTemplate(source));
            var offer = new quick.start.boot.agentplatform.sample.booking.BookingTask.Offer("race-flight",
                    new quick.start.boot.agentplatform.sample.booking.BookingTask.Trip(
                            java.time.LocalDate.now().plusDays(1), "SHA", "PEK"),
                    new java.math.BigDecimal("100.00"), java.time.Instant.now().plusSeconds(600));
            gateway.publish(offer);
            var purchase = new quick.start.boot.agentplatform.sample.booking.AirlineGateway.Purchase("race-order",
                    offer);
            try (var lock = source.getConnection();
                    var workers = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
                lock.setAutoCommit(false);
                try (var statement = lock
                    .prepareStatement("SELECT offer_id FROM AIRLINE_OFFER WHERE offer_id = 'race-flight' FOR UPDATE")) {
                    statement.executeQuery().close();
                }
                var first = workers.submit(() -> gateway.purchase(purchase));
                var second = workers.submit(() -> gateway.purchase(purchase));
                try {
                    org.awaitility.Awaitility.await()
                        .atMost(java.time.Duration.ofSeconds(5))
                        .untilAsserted(() -> assertThat(new JdbcTemplate(source).queryForObject(
                                "SELECT COUNT(*) FROM pg_stat_activity WHERE usename = current_user AND wait_event_type = 'Lock' AND query LIKE '%AIRLINE_OFFER%FOR UPDATE%'",
                                Integer.class))
                            .isGreaterThanOrEqualTo(2));
                }
                finally {
                    lock.commit();
                }
                assertThat(first.get(5, java.util.concurrent.TimeUnit.SECONDS))
                    .isEqualTo(second.get(5, java.util.concurrent.TimeUnit.SECONDS));
            }
        }
    }

    @Test
    void bothStoresUseTheSuppliedDatabaseAndSurviveReopening() {
        String url = "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
        var configuration = new BookingAssistantConfiguration();
        try (var source = configuration.bookingDataSource(url, "sa", "", "PUBLIC")) {
            new JdbcTemplate(source).update("INSERT INTO AGENT_TASK_STATE VALUES ('t', 's', 'id', 1, '{}')");
        }
        try (var source = configuration.bookingDataSource(url, "sa", "", "PUBLIC");
                var airline = configuration.airlineDataSource(url, "sa", "", "PUBLIC")) {
            assertThat(new JdbcTemplate(source).queryForObject("SELECT COUNT(*) FROM AGENT_TASK_STATE", Integer.class))
                .isEqualTo(1);
            new JdbcTemplate(airline).update("INSERT INTO AIRLINE_OFFER VALUES ('offer', '{}')");
            assertThat(new JdbcTemplate(source).queryForObject("SELECT COUNT(*) FROM AIRLINE_OFFER", Integer.class))
                .isEqualTo(1);
        }
    }

}
