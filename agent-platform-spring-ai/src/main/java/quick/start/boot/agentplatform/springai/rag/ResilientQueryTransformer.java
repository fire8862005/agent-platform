package quick.start.boot.agentplatform.springai.rag;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.rag.Query;
import org.springframework.ai.rag.preretrieval.query.transformation.QueryTransformer;

/**
 * 带硬超时与异常降级的查询改写包装器，实现 Spring AI 原生 {@link QueryTransformer}。
 * <p>
 * 用于包裹基于 LLM 的 {@code CompressionQueryTransformer}、{@code RewriteQueryTransformer}
 * 等前置改写组件： 当改写超时、抛异常或返回空查询时，自动回退到 {@code fallback}（默认保留原始
 * {@link Query}），避免检索链路因前置改写失败而中断。
 */
public final class ResilientQueryTransformer implements QueryTransformer {

    private static final Logger log = LoggerFactory.getLogger(ResilientQueryTransformer.class);

    public static final Duration DEFAULT_TIMEOUT = Duration.ofMillis(800);

    private final String name;

    private final QueryTransformer delegate;

    private final QueryTransformer fallback;

    private final Duration timeout;

    private final Executor executor;

    private ResilientQueryTransformer(Builder builder) {
        this.name = builder.name;
        this.delegate = builder.delegate;
        this.fallback = builder.fallback;
        this.timeout = builder.timeout;
        this.executor = builder.executor;
    }

    public static Builder builder(QueryTransformer delegate) {
        return new Builder(delegate);
    }

    @Override
    public Query transform(Query query) {
        Objects.requireNonNull(query, "query");
        String executionId = RagDiagnostics.executionId(query);
        long startNanos = System.nanoTime();
        RagDiagnostics.TimedOutcome<Query> outcome = RagDiagnostics.executeWithTimeout(() -> delegate.transform(query),
                timeout, executor, "query transformation interrupted");
        if (outcome.status() == RagDiagnostics.OutcomeStatus.SUCCEEDED && isValidQuery(outcome.value())) {
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
            log.debug("agent.rag.query_transform.completed executionId={} name={} degraded=false durationMs={}",
                    executionId, RagDiagnostics.label(name), elapsedMs);
            return outcome.value();
        }
        RagDiagnostics.logDegradation(log, "agent.rag.query_transform.degraded", executionId, name, outcome, timeout,
                "blank_result");
        Query recovered = applyFallback(query, executionId);
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
        log.debug("agent.rag.query_transform.completed executionId={} name={} degraded=true durationMs={}", executionId,
                RagDiagnostics.label(name), elapsedMs);
        return recovered;
    }

    private Query applyFallback(Query original, String executionId) {
        if (fallback == null) {
            return original;
        }
        try {
            Query candidate = fallback.transform(original);
            return isValidQuery(candidate) ? candidate : original;
        }
        catch (Exception error) {
            log.warn("agent.rag.query_transform.fallback_failed executionId={} name={} errorType={}", executionId,
                    RagDiagnostics.label(name), RagDiagnostics.errorType(error));
            return original;
        }
    }

    private static boolean isValidQuery(Query query) {
        return query != null && query.text() != null && !query.text().isBlank();
    }

    public static final class Builder {

        private final QueryTransformer delegate;

        private String name = "query-transformer";

        private QueryTransformer fallback;

        private Duration timeout = DEFAULT_TIMEOUT;

        private Executor executor = RagDiagnostics.defaultExecutor();

        private Builder(QueryTransformer delegate) {
            this.delegate = Objects.requireNonNull(delegate, "delegate");
        }

        public Builder name(String name) {
            this.name = RagDiagnostics.requireNonBlank(name, "name");
            return this;
        }

        public Builder fallback(QueryTransformer fallback) {
            this.fallback = fallback;
            return this;
        }

        public Builder timeout(Duration timeout) {
            this.timeout = RagDiagnostics.requirePositive(timeout, "timeout");
            return this;
        }

        public Builder executor(Executor executor) {
            this.executor = Objects.requireNonNull(executor, "executor");
            return this;
        }

        public ResilientQueryTransformer build() {
            return new ResilientQueryTransformer(this);
        }

    }

}
