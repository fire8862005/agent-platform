package quick.start.boot.agentplatform.springai;

import java.util.Objects;

/** 文本流的明确事件类型，不依赖字段是否为空判断阶段，也不绑定 HTTP 协议。 */
public sealed interface AgentStreamEvent {

    String executionId();

    record Start(String executionId) implements AgentStreamEvent {
        public Start {
            Objects.requireNonNull(executionId, "executionId");
        }
    }

    record Delta(String executionId, String text, AgentContentFormat format) implements AgentStreamEvent {
        public Delta {
            Objects.requireNonNull(executionId, "executionId");
            Objects.requireNonNull(text, "text");
            Objects.requireNonNull(format, "format");
        }
    }

    /** 业务 Agent 请求用户继续输入或完成审批，区别于仅供展示的文本。 */
    record InteractionRequested(String executionId, String interactionId, String kind, String prompt,
            AgentContentFormat format) implements AgentStreamEvent {
        public InteractionRequested {
            Objects.requireNonNull(executionId, "executionId");
            Objects.requireNonNull(interactionId, "interactionId");
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(prompt, "prompt");
            Objects.requireNonNull(format, "format");
            if (interactionId.isBlank() || kind.isBlank() || prompt.isBlank())
                throw new IllegalArgumentException("interaction fields must not be blank");
        }
    }

    record Complete(AgentClient.Answer result) implements AgentStreamEvent {
        public Complete {
            Objects.requireNonNull(result, "result");
        }

        @Override
        public String executionId() {
            return result.executionId();
        }
    }

}
