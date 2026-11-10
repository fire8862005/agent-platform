package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.sample.local.LocalToolCatalog;
import quick.start.boot.agentplatform.sample.remote.RemoteToolCatalog;
import org.springframework.web.bind.annotation.*;
import quick.start.boot.agentplatform.springai.AgentRequestExecutor;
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

    private final AgentRequestExecutor executor;

    public ToolDemoController(List<ToolCallbackProvider> providers, ObjectMapper json, AgentRequestExecutor executor) {
        this.resolver = new StaticToolCallbackResolver(
                providers.stream().flatMap(provider -> Arrays.stream(provider.getToolCallbacks())).toList());
        this.json = json;
        this.executor = executor;
    }

    @GetMapping("/local-customer/{id}")
    public ExecutionResult<String> local(@PathVariable String id) {
        return execute(LocalToolCatalog.CUSTOMER_QUERY, id);
    }

    @GetMapping("/remote-customer/{id}")
    public ExecutionResult<String> remote(@PathVariable String id) {
        return execute(RemoteToolCatalog.CUSTOMER_QUERY, id);
    }

    private ExecutionResult<String> execute(String name, String customerId) {
        return executor.call(execution -> {
            var tool = java.util.Objects.requireNonNull(resolver.resolve(name), "工具未注册");
            String value = execution.wrap(tool).call(json.valueToTree(new CustomerQuery(customerId)).toString());
            return new ExecutionResult<>(execution.executionId(), value, execution.evidence());
        });
    }

    private record CustomerQuery(String customerId) {
    }

}
