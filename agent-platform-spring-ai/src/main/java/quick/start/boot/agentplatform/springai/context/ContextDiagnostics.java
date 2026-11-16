package quick.start.boot.agentplatform.springai.context;

import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import quick.start.boot.agentplatform.springai.AgentRequestContext;

/** 上下文日志的可选执行关联；普通 ChatClient 不要求平台执行上下文。 */
final class ContextDiagnostics {

    private ContextDiagnostics() {
    }

    static String executionId(ChatClientRequest request) {
        Object value = request.context().get(AgentRequestContext.ADVISOR_CONTEXT_KEY);
        if (value instanceof AgentRequestContext execution)
            return execution.executionId();
        if (request.prompt().getOptions() instanceof ToolCallingChatOptions options
                && options.getToolContext() != null) {
            value = options.getToolContext().get(AgentRequestContext.ADVISOR_CONTEXT_KEY);
            if (value instanceof AgentRequestContext execution)
                return execution.executionId();
        }
        return "unmanaged";
    }

    static String sectionId(String value) {
        return value.substring(0, Math.min(value.length(), 128)).replaceAll("[\\p{Cntrl}\\p{Zl}\\p{Zp}]", "_");
    }

}
