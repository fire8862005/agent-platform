package quick.start.boot.agentplatform.web.defaultprotocol;

/** 默认 SSE 协议的事件名；业务自定义协议应在业务模块定义自己的常量。 */
public final class AgentSseEventNames {

    public static final String START = "start";

    public static final String DELTA = "delta";

    public static final String COMPLETE = "complete";

    public static final String INTERACTION = "interaction";

    public static final String ERROR = "error";

    private AgentSseEventNames() {
    }

}
