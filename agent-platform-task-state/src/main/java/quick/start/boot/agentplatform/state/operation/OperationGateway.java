package quick.start.boot.agentplatform.state.operation;

import java.util.Objects;
import java.util.function.Function;
import quick.start.boot.agentplatform.state.TaskKey;

/** 下游须持久化幂等键、拒绝同 key 异 payload，并提供回执查询。 */
public interface OperationGateway<P> {

    record Command<P>(TaskKey task, String operationKey, P proposal) {
        public Command {
            Objects.requireNonNull(task, "task");
            Objects.requireNonNull(proposal, "proposal");
            Objects.requireNonNull(operationKey, "operationKey");
            if (operationKey.isBlank())
                throw new IllegalArgumentException("blank operationKey");
        }
    }

    OperationReceipt execute(Command<P> command);

    OperationReceipt lookup(String operationKey);

    static <P> OperationGateway<P> of(Function<Command<P>, OperationReceipt> executor,
            Function<String, OperationReceipt> receiptLookup) {
        Objects.requireNonNull(executor, "executor");
        Objects.requireNonNull(receiptLookup, "receiptLookup");
        return new OperationGateway<>() {
            public OperationReceipt execute(Command<P> command) {
                return Objects.requireNonNull(executor.apply(command), "receipt");
            }

            public OperationReceipt lookup(String operationKey) {
                return Objects.requireNonNull(receiptLookup.apply(operationKey), "receipt");
            }
        };
    }

}
