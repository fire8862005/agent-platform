package quick.start.boot.agentplatform.core;

import java.util.List;
import java.util.Objects;

/** Stable response envelope for business queries backed by real data. */
public record AgentQueryResult<T>(int total, List<T> rows, String source, String capability, String displayMode) {

    public AgentQueryResult(int total, List<T> rows, String source) {
        this(total, rows, source, "generic.query", "table");
    }

    public AgentQueryResult {
        if (total < 0) {
            throw new IllegalArgumentException("total must not be negative");
        }
        rows = List.copyOf(Objects.requireNonNull(rows, "rows"));
        if (total < rows.size()) {
            throw new IllegalArgumentException("total must not be smaller than the returned row count");
        }
        if (source == null || source.isBlank()) {
            throw new IllegalArgumentException("source must not be blank");
        }
        if (capability == null || capability.isBlank()) {
            throw new IllegalArgumentException("capability must not be blank");
        }
        if (displayMode == null || displayMode.isBlank()) {
            throw new IllegalArgumentException("displayMode must not be blank");
        }
    }

}