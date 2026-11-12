package quick.start.boot.agentplatform.sample.booking;

/** 适配器必须保证同 key 同 payload 幂等、异 payload 拒绝并支持回执查询；下单时原子校验期望报价及有效期。 */
public interface AirlineGateway {

    BookingTask.Offer offer(String offerId);

    Receipt purchase(Purchase command);

    Receipt lookup(String operationKey);

    record Purchase(String operationKey, BookingTask.Offer expectedOffer) {
        public Purchase {
            java.util.Objects.requireNonNull(operationKey, "operationKey");
            java.util.Objects.requireNonNull(expectedOffer, "expectedOffer");
            BookingTask.require(!operationKey.isBlank(), "empty operationKey");
        }
    }

    enum Status {

        SUCCEEDED, REJECTED, PENDING, ABSENT

    }

    record Receipt(Status status, String orderId) {
        public Receipt {
            java.util.Objects.requireNonNull(status, "status");
            BookingTask.require((status == Status.SUCCEEDED) == (orderId != null), "invalid receipt");
            if (orderId != null)
                BookingTask.require(!orderId.isBlank(), "empty orderId");
        }

        public static Receipt unknown() {
            return new Receipt(Status.ABSENT, null);
        }
    }

}
