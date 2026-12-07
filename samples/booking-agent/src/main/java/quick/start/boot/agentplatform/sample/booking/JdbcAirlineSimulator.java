package quick.start.boot.agentplatform.sample.booking;

import java.time.Clock;
import java.util.UUID;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 独立数据库的本地模拟器；不对接真实航空公司或支付。 */
public final class JdbcAirlineSimulator implements AirlineGateway {

    private final JdbcTemplate jdbc;

    private final ObjectMapper json = new ObjectMapper();

    private final Clock clock;

    private final TransactionTemplate transaction;

    public JdbcAirlineSimulator(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = java.util.Objects.requireNonNull(jdbc, "jdbc");
        this.clock = java.util.Objects.requireNonNull(clock, "clock");
        this.transaction = new TransactionTemplate(
                new DataSourceTransactionManager(java.util.Objects.requireNonNull(jdbc.getDataSource(), "dataSource")));
    }

    public void publish(BookingTask.Offer offer) {
        jdbc.update("""
                MERGE INTO AIRLINE_OFFER target
                USING (VALUES (CAST(? AS VARCHAR(128)), CAST(? AS TEXT))) source(offer_id, payload)
                ON target.offer_id = source.offer_id
                WHEN MATCHED THEN UPDATE SET payload = source.payload
                WHEN NOT MATCHED THEN INSERT (offer_id, payload) VALUES (source.offer_id, source.payload)
                """, offer.offerId(), encode(offer));
    }

    public BookingTask.Offer offer(String offerId) {
        String payload = jdbc.queryForObject("SELECT payload FROM AIRLINE_OFFER WHERE offer_id = ?", String.class,
                offerId);
        try {
            return json.readValue(payload, BookingTask.Offer.class);
        }
        catch (JacksonException error) {
            throw new IllegalStateException("invalid offer", error);
        }
    }

    public Receipt purchase(Purchase command) {
        return transaction.execute(status -> purchaseOnce(command));
    }

    private Receipt purchaseOnce(Purchase command) {
        var existing = existing(command);
        if (existing != null)
            return existing;
        // 锁报价行，使模拟器的报价更新与订单插入具备一致的事务边界。
        String payload = jdbc.queryForObject("SELECT payload FROM AIRLINE_OFFER WHERE offer_id = ? FOR UPDATE",
                String.class, command.expectedOffer().offerId());
        // PostgreSQL 唯一键冲突会终止当前事务；在报价锁内重读幂等回执，避免以冲突作为正常路径。
        var concurrent = existing(command);
        if (concurrent != null)
            return concurrent;
        BookingTask.require(encode(command.expectedOffer()).equals(payload), "quote changed");
        BookingTask.require(clock.instant().isBefore(command.expectedOffer().expiresAt()), "quote expired");
        String orderId = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO AIRLINE_ORDER (operation_key, payload, order_id) VALUES (?, ?, ?)",
                command.operationKey(), encode(command.expectedOffer()), orderId);
        return new Receipt(Status.SUCCEEDED, orderId);
    }

    private Receipt existing(Purchase command) {
        var matches = jdbc.query("SELECT payload, order_id FROM AIRLINE_ORDER WHERE operation_key = ?",
                (row, index) -> {
                    BookingTask.require(row.getString("payload").equals(encode(command.expectedOffer())),
                            "operation payload changed");
                    return new Receipt(Status.SUCCEEDED, row.getString("order_id"));
                }, command.operationKey());
        return matches.isEmpty() ? null : matches.getFirst();
    }

    public Receipt lookup(String operationKey) {
        var matches = jdbc.query("SELECT order_id FROM AIRLINE_ORDER WHERE operation_key = ?",
                (row, index) -> new Receipt(Status.SUCCEEDED, row.getString("order_id")), operationKey);
        return matches.isEmpty() ? Receipt.unknown() : matches.getFirst();
    }

    private String encode(Object value) {
        try {
            return json.writeValueAsString(value);
        }
        catch (JacksonException error) {
            throw new IllegalArgumentException("invalid payload", error);
        }
    }

}
