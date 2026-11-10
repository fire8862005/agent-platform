package quick.start.boot.agentplatform.core;

/** 业务入口提供的不可变关联信息；不代表授权，也不自动启用记忆或切换工作目录。 */
public record ExecutionMetadata(String agentId, String conversationId, String subjectId, String tenantId,
        String workDir) {

    public static ExecutionMetadata empty() {
        return new ExecutionMetadata(null, null, null, null, null);
    }

    public static ExecutionMetadata forAgent(String agentId) {
        return new ExecutionMetadata(agentId, null, null, null, null);
    }

}
