package quick.start.boot.agentplatform.demo;

/** demo 自定义 SSE 协议的业务文案。 */
public final class DemoSseMessages {

    public static final String STARTED = "业务会话已开始";

    public static final String EXECUTION_FAILED = "业务请求执行失败，请通过 requestId 查询。";

    public static final String GOVERNANCE_FAILED = "执行失败或超时，请通过执行 ID 查询日志。";

    private DemoSseMessages() {
    }

}
