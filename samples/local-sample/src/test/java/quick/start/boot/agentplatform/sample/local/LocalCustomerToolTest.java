package quick.start.boot.agentplatform.sample.local;

import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LocalCustomerToolTest {

    private final LocalToolConfiguration configuration = new LocalToolConfiguration();

    @Test
    void returnsDemoSummaryForKnownCustomerAndRejectsUnknown() {
        var tool = configuration.localCustomerTool();

        assertThat(tool.queryCustomer("C1001"))
            .isEqualTo(new LocalCustomerTool.CustomerSummary("C1001", "ACTIVE", "张三（本地演示数据）"));
        assertThatThrownBy(() -> tool.queryCustomer("C9999")).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("C1001");
        assertThatThrownBy(() -> tool.queryCustomer(null)).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("C1001");
    }

    @Test
    void exposesToolCallbackUnderCatalogNameAndExecutesJsonInput() {
        var provider = configuration.localCustomerTools(configuration.localCustomerTool());
        ToolCallback[] callbacks = provider.getToolCallbacks();

        assertThat(callbacks).hasSize(1);
        assertThat(callbacks[0].getToolDefinition().name()).isEqualTo(LocalToolCatalog.CUSTOMER_QUERY);
        assertThat(callbacks[0].call("{\"customerId\":\"C1001\"}")).contains("\"customerId\":\"C1001\"")
            .contains("\"status\":\"ACTIVE\"");
    }

}
