package quick.start.boot.agentplatform.state;

import java.util.Objects;
import java.util.function.UnaryOperator;
import org.springframework.dao.OptimisticLockingFailureException;

/** 版本化纯状态变更；transform 内禁止外部副作用，CAS 冲突不自动重试。 */
public final class TaskStateTransitions<S> {

    private final TaskStateStore<S> store;

    public TaskStateTransitions(TaskStateStore<S> store) {
        this.store = Objects.requireNonNull(store, "store");
    }

    public TaskSnapshot<S> expected(TaskKey key, long version) {
        var current = store.load(key);
        if (current.version() != version)
            throw new OptimisticLockingFailureException("task version changed; reload and confirm again");
        return current;
    }

    public TaskSnapshot<S> update(TaskKey key, long version, UnaryOperator<S> transform) {
        var current = expected(key, version);
        return store.save(key,
                new StateUpdate<>(version, Objects.requireNonNull(transform.apply(current.state()), "next state")));
    }

}
