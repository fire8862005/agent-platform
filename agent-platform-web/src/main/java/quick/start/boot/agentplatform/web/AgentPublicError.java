package quick.start.boot.agentplatform.web;

import quick.start.boot.agentplatform.springai.AgentExecutionException;
import quick.start.boot.agentplatform.springai.AgentNotFoundException;
import quick.start.boot.agentplatform.springai.AgentOutputConversionException;
import quick.start.boot.agentplatform.springai.AgentRequestValidationException;

/** Safe application-facing failure fields for HTTP problem details and SSE. */
public record AgentPublicError(String code, String notice, String executionId) {

    public static final String EXECUTION_FAILED = "EXECUTION_FAILED";

    public static AgentPublicError invalidRequest(String executionId) {
        return new AgentPublicError("INVALID_REQUEST", "请求参数不合法。", executionId);
    }

    public static AgentPublicError from(Throwable error, String executionId) {
        if (error instanceof AgentRequestValidationException) {
            return invalidRequest(executionId);
        }
        if (error instanceof AgentNotFoundException) {
            return new AgentPublicError("AGENT_NOT_FOUND", "未找到可用的 Agent。", executionId);
        }
        if (error instanceof AgentExecutionException failure) {
            executionId = failure.executionId();
            if (failure.getCause() instanceof AgentOutputConversionException) {
                return new AgentPublicError("OUTPUT_CONVERSION_FAILED", "模型输出无法转换为所需格式。", executionId);
            }
        }
        return new AgentPublicError(EXECUTION_FAILED, "Agent 执行失败，请通过执行 ID 查询日志。", executionId);
    }

}
