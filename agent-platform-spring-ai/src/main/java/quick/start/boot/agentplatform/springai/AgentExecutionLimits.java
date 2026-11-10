package quick.start.boot.agentplatform.springai;

/** 根执行与全部后代共享的调用上限；业务可声明 Bean 覆盖默认值。 */
public record AgentExecutionLimits(int maxToolCalls, int maxChildCalls, int maxDepth) {

    public static final AgentExecutionLimits DEFAULT = new AgentExecutionLimits(256, 32, 4);

    public AgentExecutionLimits {
        if (maxToolCalls < 1 || maxChildCalls < 0 || maxDepth < 0) {
            throw new IllegalArgumentException("invalid execution limits");
        }
    }
}
