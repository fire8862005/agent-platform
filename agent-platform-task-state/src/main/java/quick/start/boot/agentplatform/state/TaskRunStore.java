package quick.start.boot.agentplatform.state;

import java.util.List;
import java.time.Duration;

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
     * 原子地执行合法的生命周期迁移并按命令顺序追加事件。一次迁移只增加一个状态版本；同一批次的事件共享
     * 该版本并获得连续游标。相同事件批次和命令可幂等重放；任何已用于其他命令的 {@code eventId} 均拒绝执行。
     */
    TaskRunSnapshot<S> transition(TaskKey key, TaskRunCommand<S> command);

    /**
     * 按升序返回严格晚于游标的事件；调用方负责记录最后收到的游标。
     */
    List<TaskRunEvent> eventsAfter(TaskKey key, long cursor, int limit);

    /** 原子迁移到 RUNNING 并取得新租约；重复认领不授予第二次执行权。 */
    TaskRunSnapshot<S> claim(TaskKey key, TaskRunCommand<S> command, String owner, Duration lifetime);

    /** 只续租仍有效的当前 token，不改变业务状态版本或追加业务事件。 */
    TaskRunLease renew(TaskKey key, String token, Duration lifetime);

    /** 查询可信主体下到期的运行；结果仍须用 recover 再次 CAS 校验。 */
    List<ExpiredRun<S>> expiredRuns(String tenant, String subject, int limit);

    /** 只处置过期租约，允许停放或失败/取消；不会启动 Agent。 */
    TaskRunSnapshot<S> recover(TaskKey key, TaskRunCommand<S> decision);

    record ExpiredRun<S>(TaskKey key, TaskRunSnapshot<S> snapshot) {
    }

}
