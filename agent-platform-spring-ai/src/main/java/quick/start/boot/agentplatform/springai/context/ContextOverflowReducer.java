package quick.start.boot.agentplatform.springai.context;

import java.util.List;
import org.springframework.ai.chat.messages.Message;

/**
 * 由应用显式接入的上下文裁剪策略。
 * <p>
 * 只有移除明确可省略的区段后仍超出预算时才调用。裁剪应压缩较早的会话内容， 保留当前用户消息、必要约束及完整的工具调用与响应。Advisor 保留原模型选项，
 * 并拒绝仍超出预算的结果。
 */
@FunctionalInterface
public interface ContextOverflowReducer {

    List<Message> reduce(ContextOverflowRequest request);

}
