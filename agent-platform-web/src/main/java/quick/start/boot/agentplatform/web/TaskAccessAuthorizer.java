package quick.start.boot.agentplatform.web;

import java.security.Principal;
import java.util.Objects;
import quick.start.boot.agentplatform.state.TaskKey;

/**
 * Application hook for task-level authorization after identity resolution.
 *
 * <p>
 * The framework does not inspect JWT claims or infer ACLs. Applications can implement
 * this SPI with their existing authorization service and throw a security exception when
 * the principal cannot access the resolved task.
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
