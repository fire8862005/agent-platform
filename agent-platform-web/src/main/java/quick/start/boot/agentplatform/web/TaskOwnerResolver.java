package quick.start.boot.agentplatform.web;

import java.security.Principal;
import quick.start.boot.agentplatform.state.TaskKey;

/**
 * 在 HTTP 入口解析租户、主体和任务标识。
 */
@FunctionalInterface
public interface TaskOwnerResolver {

    TaskKey resolve(Principal principal);

}
