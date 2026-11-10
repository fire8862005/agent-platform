package quick.start.boot.agentplatform.mcp;

import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.net.http.HttpTimeoutException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeoutException;
import javax.net.ssl.SSLException;
import org.springframework.web.client.RestClientResponseException;

/** 默认 HTTP broker 的安全诊断快照；与客户端模块独立，不读取异常消息。 */
record DelegationFailureDetails(String category, Integer httpStatus, String errorType, String rootCauseType) {

    static DelegationFailureDetails snapshot(String fallback, Throwable error) {
        var seen = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
        String category = fallback;
        Integer status = null;
        String type = error.getClass().getName();
        String root = type;
        while (error != null && seen.size() < 16 && seen.add(error)) {
            root = error.getClass().getName();
            String candidate = classify(error);
            if (candidate != null) {
                category = candidate;
            }
            if (error instanceof HttpFailure http) {
                status = http.status;
            }
            if (error instanceof RestClientResponseException http) {
                status = http.getStatusCode().value();
            }
            error = error.getCause();
        }
        return new DelegationFailureDetails(category, status, type, root);
    }

    private static String classify(Throwable error) {
        if (error instanceof HttpFailure || error instanceof RestClientResponseException) {
            return "HTTP";
        }
        if (error instanceof HttpTimeoutException || error instanceof SocketTimeoutException
                || error instanceof TimeoutException) {
            return "TIMEOUT";
        }
        if (error instanceof ConnectException || error instanceof UnknownHostException
                || error instanceof NoRouteToHostException) {
            return "NETWORK";
        }
        return validationOrControl(error);
    }

    private static String validationOrControl(Throwable error) {
        if (error instanceof SSLException) {
            return "TLS";
        }
        if (error instanceof InterruptedException || error instanceof CancellationException) {
            return "CANCELLED";
        }
        if (error instanceof BusinessCredentials.ExpiredCredentialsException) {
            return "EXPIRED";
        }
        if (error instanceof IdentityMismatch) {
            return "IDENTITY";
        }
        return null;
    }

    static final class HttpFailure extends RuntimeException {

        private final int status;

        HttpFailure(int status) {
            super("Credential broker request failed");
            this.status = status;
        }

    }

    static final class IdentityMismatch extends RuntimeException {

        IdentityMismatch() {
            super("Business delegation identity mismatch");
        }

    }

}
