package quick.start.boot.mdsassistant;

interface MdsQueryMetrics {

    MdsQueryMetrics NOOP = (capability, intent, source, outcome, durationMs, resultCount) -> {
    };

    void record(String capability, MdsBusinessQuery.Intent intent, String source, MdsQueryAudit.Outcome outcome,
            long durationMs, Integer resultCount);

}
