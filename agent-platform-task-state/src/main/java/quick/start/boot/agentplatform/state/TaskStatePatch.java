package quick.start.boot.agentplatform.state;

import java.util.Objects;

/** 已由应用解析并校验形状的类型化变更，绑定模型所见的状态版本。 */
public record TaskStatePatch<P>(long expectedVersion, P changes) {

    public TaskStatePatch {
        if (expectedVersion < 0)
            throw new IllegalArgumentException("expectedVersion must not be negative");
        Objects.requireNonNull(changes, "changes");
    }

}
