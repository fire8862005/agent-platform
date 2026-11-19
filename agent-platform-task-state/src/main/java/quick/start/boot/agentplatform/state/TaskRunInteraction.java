package quick.start.boot.agentplatform.state;

import java.util.Objects;

/**
 * 由应用定义的待办交互；任务暂停，直到收到可信输入或审批结果。
 */
public record TaskRunInteraction(Type type, String id, String prompt) {

    private static final int MAX_TEXT_LENGTH = 16_384;

    public enum Type {

        INPUT, APPROVAL

    }

    public TaskRunInteraction {
        Objects.requireNonNull(type, "type");
        requireText(id, "id");
        requireText(prompt, "prompt");
    }

    public static TaskRunInteraction input(String id, String prompt) {
        return new TaskRunInteraction(Type.INPUT, id, prompt);
    }

    public static TaskRunInteraction approval(String id, String prompt) {
        return new TaskRunInteraction(Type.APPROVAL, id, prompt);
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank() || value.length() > MAX_TEXT_LENGTH)
            throw new IllegalArgumentException(name + " must contain 1..16384 characters");
    }

}
