package quick.start.boot.agentplatform.springai;

/**
 * Indicates malformed JSON or an incompatible input shape in the model's structured
 * output.
 */
public final class AgentOutputConversionException extends RuntimeException {

    AgentOutputConversionException(Throwable cause) {
        super("Model output cannot be converted to the requested type", cause);
    }

}
