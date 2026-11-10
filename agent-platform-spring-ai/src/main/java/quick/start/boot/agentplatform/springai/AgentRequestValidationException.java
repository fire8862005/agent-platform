package quick.start.boot.agentplatform.springai;

/** 输入校验失败的安全异常类型，避免应用全局异常处理器暴露任意 IllegalArgumentException 消息。 */
public final class AgentRequestValidationException extends IllegalArgumentException {

    public AgentRequestValidationException(String message) {
        super(message);
    }

}
