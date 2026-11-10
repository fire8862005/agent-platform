package quick.start.boot.agentplatform.mcp.client;

import quick.start.boot.agentplatform.core.ExecutionMetadata;

/** 按连接及应用已认证的租户/主体获取短期 MCP token；实现需限制出站等待并遵守中断。 */
@FunctionalInterface
public interface McpTokenResolver {

    McpAccessToken resolve(String connection, ExecutionMetadata caller);

}
