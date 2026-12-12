package com.example.repair;

import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import quick.start.boot.agentplatform.springai.tool.GuardedToolCallback;
import quick.start.boot.agentplatform.state.TaskAgentSupport;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

final class SubmitRepair {

    static ToolCallback create(Repair repair, TaskAgentSupport<Repair.State> tasks) {
        var json = JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
        var definition = ToolDefinition.builder()
            .name("submit_repair")
            .description("提交人工确认过的报修单")
            .inputSchema("{\"type\":\"object\",\"properties\":{},\"additionalProperties\":false}")
            .build();
        var tool = new ToolCallback() {
            public ToolDefinition getToolDefinition() {
                return definition;
            }

            public String call(String input) {
                throw new IllegalArgumentException("task context required");
            }

            public String call(String input, ToolContext context) {
                var result = repair.submit(tasks.owner(context), tasks.observedVersion(context));
                return json.writeValueAsString(Repair.view(result));
            }
        };
        return new GuardedToolCallback(tool,
                new GuardedToolCallback.Policy(new GuardedToolCallback.Limits(128, 4096), (input, context) -> {
                    var args = json.readTree(input);
                    if (!args.isObject() || !args.isEmpty())
                        throw new IllegalArgumentException("expected {}");
                }, java.util.function.UnaryOperator.identity()));
    }

}
