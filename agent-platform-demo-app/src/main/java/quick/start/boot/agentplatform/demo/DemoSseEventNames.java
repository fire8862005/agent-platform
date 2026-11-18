package quick.start.boot.agentplatform.demo;

/** demo 自定义 SSE 协议；生产业务应在自己的协议模块定义同类常量。 */
public final class DemoSseEventNames {

    public static final String READY = "ready";

    public static final String CONTENT = "content";

    public static final String FINISHED = "finished";

    public static final String INTERACTION = "interaction";

    public static final String PROBLEM = "problem";

    public static final String TICK = "tick";

    private DemoSseEventNames() {
    }

}
