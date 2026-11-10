package quick.start.boot.agentplatform.mcp.client;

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

    private final McpFailureDetails details;

    McpConnectionException(String connection, Stage stage, RuntimeException error) {
        this(connection, stage,
                McpFailureDetails.snapshot(stage == Stage.CREDENTIAL ? Category.CREDENTIAL : Category.UNKNOWN, error));
    }

    private McpConnectionException(String connection, Stage stage, McpFailureDetails details) {
        super("MCP connection failed: connection=" + connection + ", stage=" + stage + ", category="
                + details.category() + ", httpStatus=" + details.httpStatus() + ", errorType=" + details.errorType()
                + ", rootCauseType=" + details.rootCauseType());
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
        return details.category();
    }

    /** SDK 没有提供结构化状态时为 null，不从消息猜测。 */
    public Integer httpStatus() {
        return details.httpStatus();
    }

    public String errorType() {
        return details.errorType();
    }

    /** 最多遍历 16 层 cause；循环或超深时返回遍历到的最后一个类型。 */
    public String rootCauseType() {
        return details.rootCauseType();
    }

}
