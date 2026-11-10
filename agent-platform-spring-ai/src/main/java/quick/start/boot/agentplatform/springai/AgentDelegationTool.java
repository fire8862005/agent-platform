package quick.start.boot.agentplatform.springai;

import org.springframework.ai.tool.ToolCallback;

/** 显式暴露一个委派目标；未被本轮 resolver 选中的目标不可调用。 */
public interface AgentDelegationTool extends ToolCallback {

    String targetAgentId();

}
