package quick.start.boot.agentplatform.mcp.client;

/** 保留定位字段，不传播包含 token、下游响应或凭据库正文的原始异常。 */
public final class McpConnectionException extends RuntimeException {

    public enum Stage {

        CREDENTIAL, INITIALIZE, DISCOVER

    }

    private final String connection;

    private final Stage stage;

    McpConnectionException(String connection, Stage stage, RuntimeException error) {
        super("MCP connection failed: connection=" + connection + ", stage=" + stage + ", errorType="
                + error.getClass().getName());
        this.connection = connection;
        this.stage = stage;
    }

    public String connection() {
        return connection;
    }

    public Stage stage() {
        return stage;
    }

}
