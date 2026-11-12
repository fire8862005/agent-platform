package quick.start.boot.agentplatform.state.operation;

import java.time.Clock;
import java.time.Duration;
import java.util.Objects;
import java.util.UUID;
import quick.start.boot.agentplatform.state.*;

/** 可选的有副作用操作协议；只查询恢复，不自动重放 execute。 */
public final class TaskOperationExecutor<S, P> {

    public record Dependencies<S, P>(TaskStateStore<S> store, TaskOperationAdapter<S, P> adapter,
            OperationGateway<P> gateway, Clock clock, Duration approvalLifetime) {
        public Dependencies {
            Objects.requireNonNull(store, "store");
            Objects.requireNonNull(adapter, "adapter");
            Objects.requireNonNull(gateway, "gateway");
            Objects.requireNonNull(clock, "clock");
            Objects.requireNonNull(approvalLifetime, "approvalLifetime");
            if (approvalLifetime.isZero() || approvalLifetime.isNegative())
                throw new IllegalArgumentException("approvalLifetime must be positive");
        }
    }

    private final Dependencies<S, P> dependencies;

    private final TaskStateTransitions<S> transitions;

    public TaskOperationExecutor(Dependencies<S, P> dependencies) {
        this.dependencies = Objects.requireNonNull(dependencies, "dependencies");
        transitions = new TaskStateTransitions<>(dependencies.store());
    }

    /** 仅由已认证的服务端确认入口调用；不要挂载为模型工具。 */
    public TaskSnapshot<S> confirm(TaskKey key, long version) {
        var current = transitions.expected(key, version);
        var op = operation(current.state());
        require(op.phase() == TaskOperation.Phase.PROPOSED, "proposal required before confirmation");
        dependencies.adapter().validate(current.state(), op.proposal());
        var approval = new OperationApproval(Math.addExact(version, 1),
                dependencies.clock().instant().plus(dependencies.approvalLifetime()));
        return save(key, current, new TaskOperation<>(TaskOperation.Phase.CONFIRMED, op.proposal(), approval, null));
    }

    public TaskSnapshot<S> execute(TaskKey key, long version) {
        var current = transitions.expected(key, version);
        var op = operation(current.state());
        require(op.phase() == TaskOperation.Phase.CONFIRMED, "operation must be confirmed");
        require(op.approval().confirmedVersion() == version, "approval does not match task version");
        require(dependencies.clock().instant().isBefore(op.approval().expiresAt()), "approval expired");
        dependencies.adapter().validate(current.state(), op.proposal());
        var execution = new TaskOperation.Execution(UUID.randomUUID().toString(), null);
        var claimed = save(key, current,
                new TaskOperation<>(TaskOperation.Phase.SUBMITTING, op.proposal(), op.approval(), execution));
        OperationReceipt receipt;
        try {
            receipt = Objects.requireNonNull(
                    dependencies.gateway()
                        .execute(new OperationGateway.Command<>(key, execution.operationKey(), op.proposal())),
                    "receipt");
        }
        catch (RuntimeException unknown) {
            return finish(key, claimed, OperationReceipt.unknown());
        }
        // 本地保存失败保留 SUBMITTING；不能误当下游失败，也不能再次执行。
        return finish(key, claimed, receipt);
    }

    public TaskSnapshot<S> reconcile(TaskKey key) {
        var current = dependencies.store().load(key);
        var op = dependencies.adapter().operation(current.state());
        if (op == null || !op.running())
            return current;
        return finish(key, current, dependencies.gateway().lookup(op.execution().operationKey()));
    }

    private TaskSnapshot<S> finish(TaskKey key, TaskSnapshot<S> current, OperationReceipt receipt) {
        var phase = switch (receipt.status()) {
            case SUCCEEDED -> TaskOperation.Phase.SUCCEEDED;
            case REJECTED -> TaskOperation.Phase.REJECTED;
            case PENDING, ABSENT -> TaskOperation.Phase.UNCERTAIN;
        };
        var op = operation(current.state());
        return save(key, current, new TaskOperation<>(phase, op.proposal(), op.approval(),
                new TaskOperation.Execution(op.execution().operationKey(), receipt.resultId())));
    }

    private TaskOperation<P> operation(S state) {
        var op = dependencies.adapter().operation(state);
        require(op != null, "operation proposal required");
        return op;
    }

    private TaskSnapshot<S> save(TaskKey key, TaskSnapshot<S> current, TaskOperation<P> operation) {
        S next = Objects.requireNonNull(dependencies.adapter().withOperation(current.state(), operation), "next state");
        require(operation.equals(dependencies.adapter().operation(next)), "adapter must preserve operation");
        return dependencies.store().save(key, new StateUpdate<>(current.version(), next));
    }

    private static void require(boolean valid, String reason) {
        if (!valid)
            throw new IllegalArgumentException(reason);
    }

}
