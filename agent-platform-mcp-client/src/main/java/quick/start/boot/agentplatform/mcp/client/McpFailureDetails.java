package quick.start.boot.agentplatform.mcp.client;

import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpTransportException;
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

import quick.start.boot.agentplatform.mcp.client.McpConnectionException.Category;

/** 只提取结构化状态与类型，不读取原始异常消息。 */
record McpFailureDetails(Category category, Integer httpStatus, String errorType, String rootCauseType) {

    static McpFailureDetails snapshot(Category fallback, Throwable error) {
        var seen = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
        Category category = fallback;
        Integer status = null;
        String root = error.getClass().getName();
        String type = root;
        while (error != null && seen.size() < 16 && seen.add(error)) {
            root = error.getClass().getName();
            Category candidate = classify(error);
            if (candidate != Category.UNKNOWN) {
                category = candidate;
            }
            if (error instanceof RestClientResponseException response) {
                status = response.getStatusCode().value();
            }
            error = error.getCause();
        }
        return new McpFailureDetails(category, status, type, root);
    }

    private static Category classify(Throwable error) {
        if (error instanceof RestClientResponseException) {
            return Category.HTTP;
        }
        if (error instanceof HttpTimeoutException || error instanceof SocketTimeoutException
                || error instanceof TimeoutException) {
            return Category.TIMEOUT;
        }
        if (error instanceof ConnectException || error instanceof UnknownHostException
                || error instanceof NoRouteToHostException) {
            return Category.NETWORK;
        }
        return protocolOrControl(error);
    }

    private static Category protocolOrControl(Throwable error) {
        if (error instanceof SSLException) {
            return Category.TLS;
        }
        if (error instanceof CancellationException || error instanceof InterruptedException) {
            return Category.CANCELLED;
        }
        if (error instanceof McpError protocol && protocol.getJsonRpcError() != null) {
            return Category.PROTOCOL;
        }
        if (error instanceof McpTransportException) {
            return Category.TRANSPORT;
        }
        return Category.UNKNOWN;
    }

}
