package quick.start.boot.agentplatform.springai;

import java.util.Objects;
import org.springframework.ai.chat.client.ChatClientResponse;

/** 服务端批次结果，index 对应输入顺序；异常与原生响应须由业务映射后再公开。 */
public sealed interface AgentChildResult {

    int index();

    String agentId();

    record Success(int index, String agentId, ChatClientResponse response) implements AgentChildResult {
        public Success {
            Objects.requireNonNull(agentId, "agentId");
            Objects.requireNonNull(response, "response");
        }
    }

    record Failure(int index, String agentId, Throwable error) implements AgentChildResult {
        public Failure {
            Objects.requireNonNull(agentId, "agentId");
            Objects.requireNonNull(error, "error");
        }
    }

}
