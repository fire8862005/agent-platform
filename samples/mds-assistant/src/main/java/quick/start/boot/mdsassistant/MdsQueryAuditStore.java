package quick.start.boot.mdsassistant;

@FunctionalInterface
interface MdsQueryAuditStore {

    MdsQueryAuditStore NOOP = event -> {
    };

    void append(MdsQueryAudit event);

}
