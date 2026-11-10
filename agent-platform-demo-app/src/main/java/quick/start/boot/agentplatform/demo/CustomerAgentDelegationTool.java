package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.springai.AgentDelegationTool;
import quick.start.boot.agentplatform.springai.AgentRequest;
import quick.start.boot.agentplatform.springai.AgentRequestContext;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.definition.ToolDefinition;

/** 目标由服务端固定；模型只能提供客户编号，不能自行选择其他 Agent。 */
public final class CustomerAgentDelegationTool implements AgentDelegationTool {

    private final ObjectMapper json;

    public CustomerAgentDelegationTool(ObjectMapper json) {
        this.json = json;
    }

    @Override
    public String targetAgentId() {
        return "customer";
    }

    @Override
    public ToolDefinition getToolDefinition() {
        return ToolDefinition.builder().name("delegate_customer_query").description("委派客户助手查询客户信息").inputSchema("""
                {"type":"object","properties":{"customerId":{"type":"string","minLength":1}},
                 "required":["customerId"],"additionalProperties":false}
                """).build();
    }

    @Override
    public String call(String input) {
        throw new IllegalStateException("委派工具必须在 Runtime 托管的 ToolContext 中执行");
    }

    @Override
    public String call(String input, ToolContext toolContext) {
        Arguments arguments;
        try {
            arguments = json.readValue(input, Arguments.class);
        }
        catch (JsonProcessingException error) {
            throw new IllegalArgumentException("委派参数必须是包含 customerId 的 JSON 对象", error);
        }
        if (arguments == null || arguments.customerId() == null || arguments.customerId().isBlank()) {
            throw new IllegalArgumentException("customerId 不能为空");
        }
        var context = AgentRequestContext.fromContext(toolContext.getContext());
        var child = context
            .callAgent(AgentRequest.builder("使用工具查询客户 " + arguments.customerId()).agentId(targetAgentId()).build());
        // 子模型摘要返回父模型继续组织回答；它不是父执行的客户事实证据。
        return child.chatResponse().getResult().getOutput().getText();
    }

    private record Arguments(String customerId) {
    }

}
