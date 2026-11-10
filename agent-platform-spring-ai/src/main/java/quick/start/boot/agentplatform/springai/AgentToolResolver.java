package quick.start.boot.agentplatform.springai;

import java.util.List;
import org.springframework.ai.tool.ToolCallback;

/**
 * 按本次问题和可信上下文选择要暴露给模型的工具；不负责执行工具或执行权限校验。
 */
@FunctionalInterface
public interface AgentToolResolver {

    List<ToolCallback> resolve(AgentToolRequest request);

}
