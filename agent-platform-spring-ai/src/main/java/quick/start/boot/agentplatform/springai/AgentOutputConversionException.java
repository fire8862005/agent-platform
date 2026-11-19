package quick.start.boot.agentplatform.springai;

/**
 * 模型的结构化输出不是有效 JSON，或其结构与目标类型不兼容时抛出的异常。
 */
public final class AgentOutputConversionException extends RuntimeException {

    AgentOutputConversionException(Throwable cause) {
        super("Model output cannot be converted to the requested type", cause);
    }

}
