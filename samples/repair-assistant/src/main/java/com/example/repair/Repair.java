package com.example.repair;

import java.time.*;
import java.util.*;
import java.util.function.BiPredicate;
import quick.start.boot.agentplatform.state.*;
import quick.start.boot.agentplatform.state.operation.*;

public final class Repair {

    public record Details(String device, String issue, String location, Instant visit) {
    }

    public record State(TaskOperation<Details> operation) {
    }

    record Amendment(String issue, String location, Instant visit) {
    }

    public record Progress(long version, Details details, TaskOperation.Phase phase, String ticket) {
    }

    final TaskStateStore<State> store;

    final BiPredicate<TaskKey, String> allowed;

    final TaskOperationExecutor<State, Details> operations;

    public Repair(TaskStateStore<State> store, BiPredicate<TaskKey, String> allowed, OperationGateway<Details> gateway,
            Clock clock) {
        this.store = store;
        this.allowed = allowed;
        var adapter = TaskOperationAdapter.of(State::operation, (state, op) -> new State(op), (state, details) -> {
            if (details.issue() == null || details.location() == null || details.visit() == null)
                throw new IllegalArgumentException("请补齐故障、地点和预约时间");
            if (!details.visit().isAfter(clock.instant()))
                throw new IllegalArgumentException("请重新选择预约时间");
        });
        operations = new TaskOperationExecutor<>(
                new TaskOperationExecutor.Dependencies<>(store, adapter, gateway, clock, Duration.ofMinutes(10)));
    }

    TaskSnapshot<State> current(TaskKey owner) {
        var snapshot = store.load(owner);
        authorize(owner, snapshot.state().operation().proposal().device());
        return snapshot;
    }

    void authorize(TaskKey owner, String device) {
        if (!allowed.test(owner, device))
            throw new SecurityException("设备不可用");
    }

    TaskSnapshot<State> submit(TaskKey owner, long version) {
        current(owner);
        return operations.execute(owner, version);
    }

    static TaskStatePatchResolution<State> amend(TaskSnapshot<State> seen, TaskSnapshot<State> current,
            Amendment patch) {
        if (seen.version() != current.version())
            return new TaskStatePatchResolution.Conflict<>(List.of("details"), "请核对最新报修单");
        var op = current.state().operation();
        if (op.execution() != null)
            return new TaskStatePatchResolution.Rejected<>("已提交的工单不能修改");
        var old = op.proposal();
        var next = new Details(old.device(), field(patch.issue(), old.issue()), field(patch.location(), old.location()),
                patch.visit() == null ? old.visit() : patch.visit());
        if (next.equals(old))
            return new TaskStatePatchResolution.ClarificationRequired<>(List.of("请说明要修改的内容"));
        return new TaskStatePatchResolution.Apply<>(new State(TaskOperation.proposed(next)));
    }

    private static String field(String value, String previous) {
        return value == null || value.isBlank() ? previous : value.strip();
    }

    static Progress view(TaskSnapshot<State> snapshot) {
        var op = snapshot.state().operation();
        return new Progress(snapshot.version(), op.proposal(), op.phase(),
                op.execution() == null ? null : op.execution().resultId());
    }

}
