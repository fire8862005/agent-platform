package quick.start.boot.agentplatform.state;

/** 身份来自服务端认证；taskId 不复用 conversationId。 */
public record TaskKey(String tenant, String subject, String taskId) {

    private static final int MAX_COMPONENT_LENGTH = 128;

    public TaskKey {
        requireIdentity(tenant);
        requireIdentity(subject);
        requireIdentity(taskId);
    }

    private static void requireIdentity(String value) {
        if (value == null || value.isBlank() || value.length() > MAX_COMPONENT_LENGTH) {
            throw new IllegalArgumentException("task identity must contain 1..128 characters per component");
        }
    }
}
