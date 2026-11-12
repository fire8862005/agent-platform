package quick.start.boot.agentplatform.state;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/** 每次请求/订阅独立创建；跨原生工具循环的浅复制传递本轮模型所见快照。 */
public final class TaskStateSlot {

    private final AtomicReference<TaskSnapshot<?>> current = new AtomicReference<>();

    public TaskSnapshot<?> snapshot() {
        var snapshot = current.get();
        if (snapshot == null)
            throw new IllegalStateException("task state has not been projected for this request");
        return snapshot;
    }

    public <S> TaskSnapshot<S> snapshot(Class<S> stateType) {
        Objects.requireNonNull(stateType, "stateType");
        var observed = snapshot();
        return new TaskSnapshot<>(observed.version(), stateType.cast(observed.state()));
    }

    void refresh(TaskSnapshot<?> snapshot) {
        current.set(Objects.requireNonNull(snapshot, "snapshot"));
    }

}
