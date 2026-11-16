package quick.start.boot.agentplatform.springai.context;

import java.util.List;
import org.springframework.ai.chat.messages.Message;

/**
 * Application supplied, opt-in reduction for an assembled prompt that remains over
 * budget. The reducer is called only after explicitly omittable sections have been
 * removed and the input still exceeds the configured limit. It should reduce older
 * conversation content while preserving the current user message, required constraints,
 * and complete tool exchanges. The advisor keeps the original model options and rejects a
 * result that is still over budget.
 */
@FunctionalInterface
public interface ContextOverflowReducer {

    List<Message> reduce(ContextOverflowRequest request);

}
