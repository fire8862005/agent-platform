package quick.start.boot.agentplatform.state;

/** 替换内容和期望版本一起提交；未匹配时不修改数据库。 */
public record StateUpdate<S>(long expectedVersion, S state) {
    public StateUpdate {
        if (expectedVersion < 0 || expectedVersion == Long.MAX_VALUE)
            throw new IllegalArgumentException("invalid expected state version");
        java.util.Objects.requireNonNull(state, "state");
    }
}
