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

/** 保留定位字段，不传播包含 token、下游响应或凭据库正文的原始异常。 */
public final class McpConnectionException extends RuntimeException {

    public enum Stage {

        CREDENTIAL, CREATE, INITIALIZE, DISCOVER

    }

    public enum Category {

        CREDENTIAL, HTTP, TIMEOUT, NETWORK, TLS, CANCELLED, PROTOCOL, TRANSPORT, UNKNOWN

    }

    private final String connection;

    private final Stage stage;

    private final Details details;

    McpConnectionException(String connection, Stage stage, RuntimeException error) {
        this(connection, stage, snapshot(stage, error));
    }

    private McpConnectionException(String connection, Stage stage, Details details) {
        super("MCP connection failed: connection=" + connection + ", stage=" + stage + ", category=" + details.category
                + ", httpStatus=" + details.httpStatus + ", errorType=" + details.errorType + ", rootCauseType="
                + details.rootCauseType);
        this.connection = connection;
        this.stage = stage;
        this.details = details;
    }

    public String connection() {
        return connection;
    }

    public Stage stage() {
        return stage;
    }

    public Category category() {
        return details.category;
    }

    /** SDK 没有提供结构化状态时为 null，不从消息猜测。 */
    public Integer httpStatus() {
        return details.httpStatus;
    }

    public String errorType() {
        return details.errorType;
    }

    /** 最多遍历 16 层 cause；循环或超深时返回遍历到的最后一个类型。 */
    public String rootCauseType() {
        return details.rootCauseType;
    }

    private static Details snapshot(Stage stage, Throwable error) {
        var seen = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
        Category category = stage == Stage.CREDENTIAL ? Category.CREDENTIAL : Category.UNKNOWN;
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
        return new Details(category, status, type, root);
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

    private record Details(Category category, Integer httpStatus, String errorType, String rootCauseType) {
    }

}
