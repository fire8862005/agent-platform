package quick.start.boot.agentplatform.state;

public interface TaskStateStore<S> {

    /** 同一身份的重复创建返回已存状态，不覆盖。 */
    TaskSnapshot<S> create(TaskKey key, S initialState);

    TaskSnapshot<S> load(TaskKey key);

    /**
     * 仅当 {@code update.expectedVersion()} 与存储版本一致时替换状态。
     * @return 保存后的快照，其版本恰好为 {@code update.expectedVersion() + 1}
     * @throws org.springframework.dao.OptimisticLockingFailureException 指定身份或版本不匹配时
     */
    TaskSnapshot<S> save(TaskKey key, StateUpdate<S> update);

}
