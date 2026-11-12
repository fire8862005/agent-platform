package quick.start.boot.agentplatform.state;

import java.util.Objects;
import org.springframework.ai.chat.model.ToolContext;

/** 把当前可信工具上下文中的观察版本绑定到类型化补丁。 */
public final class TaskStatePatchAccess<S, P> {

    private final TaskAgentSupport<S> support;

    private final Class<S> stateType;

    private final TaskStatePatchCoordinator<S, P> coordinator;

    TaskStatePatchAccess(TaskAgentSupport<S> support, Class<S> stateType, TaskStatePatchCoordinator<S, P> coordinator) {
        this.support = Objects.requireNonNull(support, "support");
        this.stateType = Objects.requireNonNull(stateType, "stateType");
        this.coordinator = Objects.requireNonNull(coordinator, "coordinator");
    }

    public TaskStatePatchResult<S> apply(ToolContext context, P changes) {
        var observed = support.observedSnapshot(context, stateType);
        var patch = new TaskStatePatch<>(observed.version(), Objects.requireNonNull(changes, "changes"));
        return coordinator.apply(support.owner(), observed, patch);
    }

}
