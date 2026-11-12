package quick.start.boot.agentplatform.state;

public interface TaskStateStore<S> {

    /** 同一身份的重复创建返回已存状态，不覆盖。 */
    TaskSnapshot<S> create(TaskKey key, S initialState);

    TaskSnapshot<S> load(TaskKey key);

    TaskSnapshot<S> save(TaskKey key, StateUpdate<S> update);

}
