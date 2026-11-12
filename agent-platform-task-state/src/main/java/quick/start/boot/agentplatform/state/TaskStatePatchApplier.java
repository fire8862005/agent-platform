package quick.start.boot.agentplatform.state;

/** 应用拥有的纯领域边界：合并字段、校验约束或在歧义时拒绝补丁。 */
@FunctionalInterface
public interface TaskStatePatchApplier<S, P> {

    S apply(S currentState, P changes);

}
