package quick.start.boot.agentplatform.springai;

/** 根据本次请求选择工具组；不负责工具执行或权限校验。 */
@FunctionalInterface
public interface AgentToolGroupSelector {

    String select(AgentToolRequest request);

}
