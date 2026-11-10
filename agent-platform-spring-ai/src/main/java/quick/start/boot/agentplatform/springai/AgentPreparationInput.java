package quick.start.boot.agentplatform.springai;

import quick.start.boot.agentplatform.core.ExecutionMetadata;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** 已绑定目标的准备输入；context 的运行引用按请求归属传递。 */
public record AgentPreparationInput(ExecutionMetadata metadata, String message, Map<String, Object> context) {

    public AgentPreparationInput {
        Objects.requireNonNull(metadata, "metadata");
        Objects.requireNonNull(message, "message");
        context = Collections.unmodifiableMap(new LinkedHashMap<>(Objects.requireNonNull(context, "context")));
    }

}
