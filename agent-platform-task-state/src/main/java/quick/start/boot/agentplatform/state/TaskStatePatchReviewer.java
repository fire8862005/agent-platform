package quick.start.boot.agentplatform.state;

/** 应用拥有的纯函数边界：比较模型所见快照、当前快照和补丁并给出明确处理结论。 */
@FunctionalInterface
public interface TaskStatePatchReviewer<S, P> {

    TaskStatePatchResolution<S> review(TaskSnapshot<S> observed, TaskSnapshot<S> current, P changes);

}
