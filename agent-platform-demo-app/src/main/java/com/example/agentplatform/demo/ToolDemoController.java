package com.example.agentplatform.demo;

import com.example.agentplatform.core.*;
import com.example.agentplatform.sample.local.LocalToolCatalog;
import com.example.agentplatform.sample.remote.RemoteToolCatalog;
import org.springframework.web.bind.annotation.*;
import com.example.agentplatform.springai.EvidenceToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.resolution.StaticToolCallbackResolver;
import java.util.List;
import java.util.Arrays;
import com.fasterxml.jackson.databind.ObjectMapper;

@RestController
@RequestMapping("/api/tools")
public class ToolDemoController {

    private final StaticToolCallbackResolver resolver;

    private final ObjectMapper json;

    public ToolDemoController(List<ToolCallbackProvider> providers, ObjectMapper json) {
        this.resolver = new StaticToolCallbackResolver(
                providers.stream().flatMap(provider -> Arrays.stream(provider.getToolCallbacks())).toList());
        this.json = json;
    }

    @GetMapping("/local-customer/{id}")
    public ToolEvidence local(@PathVariable String id) {
        return execute(LocalToolCatalog.CUSTOMER_QUERY, id);
    }

    @GetMapping("/remote-customer/{id}")
    public ToolEvidence remote(@PathVariable String id) {
        return execute(RemoteToolCatalog.CUSTOMER_QUERY, id);
    }

    private ToolEvidence execute(String name, String customerId) {
        var tool = java.util.Objects.requireNonNull(resolver.resolve(name), "工具未注册");
        var trace = new EvidenceTrace();
        var callback = new EvidenceToolCallback(tool, trace, json);
        try {
            callback.call(json.valueToTree(new CustomerQuery(customerId)).toString());
        }
        catch (RuntimeException error) {
            // 学习接口直接展示失败证据；Agent 问答接口仍由 AgentExecutionException 负责 HTTP 错误交付。
            return trace.snapshot().getFirst();
        }
        return trace.snapshot().getFirst();
    }

    private record CustomerQuery(String customerId) {
    }

}
