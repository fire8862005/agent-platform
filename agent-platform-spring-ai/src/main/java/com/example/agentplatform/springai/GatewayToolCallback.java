package com.example.agentplatform.springai;

import com.example.agentplatform.core.*;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import org.springframework.ai.tool.ToolCallback;

/** 每次请求创建回调，将本地和远程工具统一送入网关；身份不取自模型参数。 */
public final class GatewayToolCallback implements ToolCallback {

    private final RegisteredTool tool;

    private final ToolExecutionGateway gateway;

    private final ToolInvocationContext context;

    private final EvidenceTrace trace;

    private final ObjectMapper json;

    public GatewayToolCallback(RegisteredTool tool, ToolExecutionGateway gateway, ToolInvocationContext context,
            EvidenceTrace trace, ObjectMapper json) {
        this.tool = tool;
        this.gateway = gateway;
        this.context = context;
        this.trace = trace;
        this.json = json;
    }

    @Override
    public org.springframework.ai.tool.definition.ToolDefinition getToolDefinition() {
        try {
            return org.springframework.ai.tool.definition.ToolDefinition.builder()
                .name(tool.definition().name())
                .description(tool.definition().description())
                .inputSchema(json.writeValueAsString(tool.definition().inputSchema()))
                .build();
        }
        catch (Exception error) {
            throw new IllegalArgumentException("工具 Schema 无法序列化", error);
        }
    }

    @Override
    public String call(String input) {
        Map<String, Object> arguments;
        try {
            arguments = json.readValue(input, new TypeReference<Map<String, Object>>() {
            });
        }
        catch (Exception error) {
            trace.add(new ToolEvidence(tool.definition().name(), tool.definition().kind().name(), Map.of(),
                    Map.of(ToolEvidence.ERROR_FIELD, "工具参数必须是 JSON 对象"), ToolEvidence.Status.BLOCKED,
                    java.time.Instant.now(), 0));
            throw new ToolRejectedException("工具参数必须是 JSON 对象");
        }
        var evidence = gateway.execute(tool.definition(), tool.handler(), arguments, context, trace);
        try {
            return json.writeValueAsString(evidence.result());
        }
        catch (Exception error) {
            throw new IllegalStateException("工具结果无法序列化", error);
        }
    }

}
