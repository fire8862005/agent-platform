package quick.start.boot.agentplatform.mcp.client;

import io.modelcontextprotocol.client.McpSyncClient;
import quick.start.boot.agentplatform.core.ExecutionMetadata;
import quick.start.boot.agentplatform.springai.AgentPreparationContext;

/** 原生 Client 创建边界；发现、工具治理和执行资源回收仍由 McpAgentTools 管理。 */
@FunctionalInterface
public interface McpClientFactory {

    /**
     * 返回本次执行独占且未初始化的 Client，不得缓存或跨执行共享。创建失败前的资源由工厂释放， 或立即通过 context.register 注册；网络操作应遵守
     * context.remaining() 与取消信号。
     */
    McpSyncClient create(String connection, ExecutionMetadata caller, AgentPreparationContext context);

}
