package quick.start.boot.agentplatform.web;

import java.security.Principal;
import java.util.Objects;
import quick.start.boot.agentplatform.state.TaskKey;

/**
 * 在身份解析完成后执行应用自己的任务级授权检查。
 *
 * <p>
 * 框架不解析 JWT 声明，也不推断 ACL。应用可接入现有授权服务， 并在主体无权访问已解析的任务时抛出安全异常。
 * </p>
 */
@FunctionalInterface
public interface TaskAccessAuthorizer {

    void authorize(Principal principal, TaskKey task);

    static TaskAccessAuthorizer allowAll() {
        return (principal, task) -> {
            Objects.requireNonNull(task, "task");
        };
    }

}
