package quick.start.boot.agentplatform.state.operation;

import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Function;

/** 状态访问/替换必须为纯函数；validate 在确认和执行前调用，可查询业务系统并执行授权校验。 */
public interface TaskOperationAdapter<S, P> {

    TaskOperation<P> operation(S state);

    S withOperation(S state, TaskOperation<P> operation);

    void validate(S state, P proposal);

    static <S, P> TaskOperationAdapter<S, P> of(Function<S, TaskOperation<P>> operationReader,
            BiFunction<S, TaskOperation<P>, S> operationWriter, BiConsumer<S, P> validator) {
        Objects.requireNonNull(operationReader, "operationReader");
        Objects.requireNonNull(operationWriter, "operationWriter");
        Objects.requireNonNull(validator, "validator");
        return new TaskOperationAdapter<>() {
            public TaskOperation<P> operation(S state) {
                return operationReader.apply(state);
            }

            public S withOperation(S state, TaskOperation<P> operation) {
                return operationWriter.apply(state, operation);
            }

            public void validate(S state, P proposal) {
                validator.accept(state, proposal);
            }
        };
    }

}
