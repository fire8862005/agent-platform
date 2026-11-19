package quick.start.boot.agentplatform.state;

import java.util.List;

/**
 * 可选的任务交互与事件日志持久化契约，独立于聊天记忆。
 */
public interface TaskRunStore<S> {

    /**
     * 幂等地创建任务和首个事件；重复创建不覆盖已有状态。
     */
    TaskRunSnapshot<S> create(TaskKey key, S initialState, String eventId);

    TaskRunSnapshot<S> load(TaskKey key);

    /**
     * 原子地执行合法的生命周期迁移并追加一个事件。相同 {@code eventId} 和命令可幂等重放； 同一 {@code eventId} 用于不同命令时拒绝执行。
     */
    TaskRunSnapshot<S> transition(TaskKey key, TaskRunCommand<S> command);

    /**
     * 按升序返回严格晚于游标的事件；调用方负责记录最后收到的游标。
     */
    List<TaskRunEvent> eventsAfter(TaskKey key, long cursor, int limit);

}
