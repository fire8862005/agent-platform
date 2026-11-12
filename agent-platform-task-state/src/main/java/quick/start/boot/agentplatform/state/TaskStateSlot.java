package quick.start.boot.agentplatform.state;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/** 每次请求/订阅独立创建；跨原生工具循环的浅复制传递本轮模型所见快照。 */
public final class TaskStateSlot<S> {

    private final AtomicReference<TaskSnapshot<S>> current = new AtomicReference<>();

    public TaskSnapshot<S> snapshot() {
        return Objects.requireNonNull(current.get(), "task state has not been projected for this request");
    }

    void refresh(TaskSnapshot<S> snapshot) {
        current.set(Objects.requireNonNull(snapshot, "snapshot"));
    }

}
