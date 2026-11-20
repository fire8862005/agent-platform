package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.springai.AgentToolGroupRegistry;
import quick.start.boot.agentplatform.springai.AgentToolGroupResolver;
import quick.start.boot.agentplatform.springai.AgentToolRequest;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AgentToolGroupResolverTest {

    @Test
    void resolvesOneRegisteredGroupAndReturnsEmptyForUnknownGroup() {
        ToolCallback customer = tool("crm.customer.query");
        ToolCallback order = tool("oms.order.query");
        var registry = AgentToolGroupRegistry.builder().group("customer", customer).group("order", order).build();
        var resolver = AgentToolGroupResolver.byContext(registry, "domain");

        assertThat(resolver.resolve(new AgentToolRequest("查询", Map.of("domain", "customer"))))
            .containsExactly(customer);
        assertThat(resolver.resolve(new AgentToolRequest("查询", Map.of("domain", "unknown")))).isEmpty();
    }

    @Test
    void rejectsDuplicateGroupNames() {
        var builder = AgentToolGroupRegistry.builder().group("customer", List.of(tool("one")));

        assertThatIllegalArgumentException().isThrownBy(() -> builder.group("customer", List.of(tool("two"))))
            .withMessageContaining("工具组已注册");
    }

    private static ToolCallback tool(String name) {
        ToolCallback callback = mock(ToolCallback.class);
        when(callback.getToolDefinition())
            .thenReturn(ToolDefinition.builder().name(name).description(name).inputSchema("{}").build());
        return callback;
    }

}
