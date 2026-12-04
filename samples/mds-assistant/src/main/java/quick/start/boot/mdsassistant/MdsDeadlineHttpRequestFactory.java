package quick.start.boot.mdsassistant;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

import org.springframework.http.HttpMethod;
import org.springframework.http.client.ClientHttpRequest;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import quick.start.boot.agentplatform.core.BusinessQueryPlanExecutor;

/**
 * 将组合计划的整单剩余 deadline 传递到单次 MDS HTTP 请求超时（连接建立仍受 {@link HttpClient#connectTimeout()}
 * 上限约束）；该机制提供预算驱动的请求超时控制，不等同于抢占式硬实时线程取消。
 */
final class MdsDeadlineHttpRequestFactory implements ClientHttpRequestFactory {

    static final ScopedValue<DeadlineBudget> ACTIVE_BUDGET = ScopedValue.newInstance();

    private final HttpClient httpClient;

    private final Duration defaultReadTimeout;

    private final Clock clock;

    MdsDeadlineHttpRequestFactory(HttpClient httpClient, Duration defaultReadTimeout) {
        this(httpClient, defaultReadTimeout, Clock.systemUTC());
    }

    MdsDeadlineHttpRequestFactory(HttpClient httpClient, Duration defaultReadTimeout, Clock clock) {
        this.httpClient = Objects.requireNonNull(httpClient, "httpClient");
        this.defaultReadTimeout = Objects.requireNonNull(defaultReadTimeout, "defaultReadTimeout");
        if (defaultReadTimeout.isZero() || defaultReadTimeout.isNegative()) {
            throw new IllegalArgumentException("defaultReadTimeout must be positive");
        }
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public ClientHttpRequest createRequest(URI uri, HttpMethod httpMethod) throws IOException {
        Duration effectiveTimeout = defaultReadTimeout;
        if (ACTIVE_BUDGET.isBound()) {
            DeadlineBudget budget = ACTIVE_BUDGET.get();
            budget.markClamped(false);
            Instant deadline = budget.deadline();
            Duration remaining = Duration.between(clock.instant(), deadline);
            if (remaining.isZero() || remaining.isNegative()) {
                throw new BusinessQueryPlanExecutor.PlanDeadlineExceededException("mds-http", uri.getPath(), deadline);
            }
            if (remaining.compareTo(effectiveTimeout) <= 0) {
                effectiveTimeout = remaining;
                budget.markClamped(true);
            }
        }
        var delegate = new JdkClientHttpRequestFactory(httpClient);
        delegate.setReadTimeout(effectiveTimeout);
        return delegate.createRequest(uri, httpMethod);
    }

    /**
     * 每次组合查询独享的 deadline 预算追踪；记录最近一次下游 HTTP 请求的 read/request timeout 是否被整单剩余时间收紧（不包含独立
     * {@link HttpClient#connectTimeout()}），避免将独立单请求超时或未到期的连接超时误判为整单 deadline。
     */
    static final class DeadlineBudget {

        private final Instant deadline;

        private boolean lastRequestClampedByDeadline;

        DeadlineBudget(Instant deadline) {
            this.deadline = Objects.requireNonNull(deadline, "deadline");
        }

        Instant deadline() {
            return deadline;
        }

        void markClamped(boolean clamped) {
            this.lastRequestClampedByDeadline = clamped;
        }

        boolean wasLastRequestClampedByDeadline() {
            return lastRequestClampedByDeadline;
        }

    }

}
