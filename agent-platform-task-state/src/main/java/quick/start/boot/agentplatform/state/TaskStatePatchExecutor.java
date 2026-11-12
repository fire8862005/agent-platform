package quick.start.boot.agentplatform.state;

import java.util.Objects;

/** 将已解析的类型化补丁绑定到预期版本并以 CAS 保存；冲突不自动重试。 */
public final class TaskStatePatchExecutor<S, P> {

    private final TaskStateTransitions<S> transitions;

    private final TaskStatePatchApplier<S, P> applier;

    public TaskStatePatchExecutor(TaskStateStore<S> store, TaskStatePatchApplier<S, P> applier) {
        transitions = new TaskStateTransitions<>(Objects.requireNonNull(store, "store"));
        this.applier = Objects.requireNonNull(applier, "applier");
    }

    public TaskSnapshot<S> apply(TaskKey key, TaskStatePatch<P> patch) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(patch, "patch");
        return transitions.update(key, patch.expectedVersion(), current -> applier.apply(current, patch.changes()));
    }

}
