package quick.start.boot.agentplatform.springai.context;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;

/** 确定性地丢弃较早的完整对话轮次，保留系统约束和最近的用户轮次。 */
public final class RecentTurnsContextOverflowReducer implements ContextOverflowReducer {

    private final int maxTurns;

    public RecentTurnsContextOverflowReducer(int maxTurns) {
        if (maxTurns < 1) {
            throw new IllegalArgumentException("maxTurns must be positive");
        }
        this.maxTurns = maxTurns;
    }

    @Override
    public List<Message> reduce(ContextOverflowRequest request) {
        List<Message> messages = Objects.requireNonNull(request, "request").messages();
        int turnCount = (int) messages.stream().filter(UserMessage.class::isInstance).count();
        if (turnCount <= maxTurns) {
            return messages;
        }

        int turnsToSkip = turnCount - maxTurns;
        int firstUserMessage = firstUserMessage(messages);
        int firstRetainedTurn = firstRetainedTurn(messages, turnsToSkip);
        return retain(messages, firstUserMessage, firstRetainedTurn);
    }

    private int firstUserMessage(List<Message> messages) {
        for (int index = 0; index < messages.size(); index++) {
            if (messages.get(index) instanceof UserMessage) {
                return index;
            }
        }
        return messages.size();
    }

    private int firstRetainedTurn(List<Message> messages, int turnsToSkip) {
        int skippedTurns = 0;
        for (int index = 0; index < messages.size(); index++) {
            if (messages.get(index) instanceof UserMessage && skippedTurns++ >= turnsToSkip) {
                return index;
            }
        }
        return messages.size();
    }

    private List<Message> retain(List<Message> messages, int firstUserMessage, int firstRetainedTurn) {
        List<Message> retained = new ArrayList<>();
        for (int index = 0; index < messages.size(); index++) {
            Message message = messages.get(index);
            if (index < firstUserMessage || message instanceof SystemMessage || index >= firstRetainedTurn) {
                retained.add(message);
            }
        }
        return List.copyOf(retained);
    }

}
