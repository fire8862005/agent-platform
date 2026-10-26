package com.example.agentplatform.springai;

/** 携带执行 ID，让应用交付层返回可检索的错误，不公开底层异常消息。 */
public final class AgentExecutionException extends RuntimeException {

    private final String executionId;

    public AgentExecutionException(String executionId, Throwable cause) {
        super("Agent 执行失败", cause);
        this.executionId = executionId;
    }

    public String executionId() {
        return executionId;
    }

}
