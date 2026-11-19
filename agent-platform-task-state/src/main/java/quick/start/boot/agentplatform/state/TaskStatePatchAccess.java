package quick.start.boot.agentplatform.state;

import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.model.ToolContext;
import quick.start.boot.agentplatform.springai.AgentRequestContext;

/** 把当前可信工具上下文中的观察版本绑定到类型化补丁。 */
public final class TaskStatePatchAccess<S, P> {

    private static final Logger log = LoggerFactory.getLogger(TaskStatePatchAccess.class);

    private final TaskAgentSupport<S> support;

    private final Class<S> stateType;

    private final TaskStatePatchCoordinator<S, P> coordinator;

    TaskStatePatchAccess(TaskAgentSupport<S> support, Class<S> stateType, TaskStatePatchCoordinator<S, P> coordinator) {
        this.support = Objects.requireNonNull(support, "support");
        this.stateType = Objects.requireNonNull(stateType, "stateType");
        this.coordinator = Objects.requireNonNull(coordinator, "coordinator");
    }

    public TaskStatePatchResult<S> apply(ToolContext context, P changes) {
        var observed = observed(context);
        var patch = new TaskStatePatch<>(observed.version(), Objects.requireNonNull(changes, "changes"));
        Object value = context.getContext().get(AgentRequestContext.ADVISOR_CONTEXT_KEY);
        String executionId = value instanceof AgentRequestContext execution ? execution.executionId() : "unmanaged";
        var owner = support.owner(context);
        String taskId = owner.taskId().replaceAll("[\\p{Cntrl}\\p{Zl}\\p{Zp}]", "_");
        log.debug("agent.state.patch.start executionId={} taskId={} observedVersion={}", executionId, taskId,
                observed.version());
        var result = coordinator.apply(owner, observed, patch);
        log.debug("agent.state.patch.end executionId={} taskId={} resultType={}", executionId, taskId,
                result.getClass().getSimpleName());
        return result;
    }

    /**
     * Validates this request's trusted task binding and returns its projected snapshot.
     */
    public TaskSnapshot<S> observed(ToolContext context) {
        return support.observedSnapshot(context, stateType);
    }

}
