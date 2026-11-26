package quick.start.boot.agentplatform.springai;

/**
 * 在顶层请求进入注册表前选择实际执行的 Agent；子 Agent 调用不重复路由。
 * <p>
 * 返回的 ID 必须对应已注册定义。路由只选择执行定义，不代替目标 Agent 的工具授权或业务鉴权。
 * </p>
 */
@FunctionalInterface
public interface AgentRoutePolicy {

    String route(AgentRequest request);

    static AgentRoutePolicy identity() {
        return request -> request.metadata().agentId();
    }

}
