package quick.start.boot.agentplatform.sample.local;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

public final class LocalCustomerTool {

    private static final String SAMPLE_CUSTOMER_ID = "C1001";

    private static final String ACTIVE_STATUS = "ACTIVE";

    @Tool(name = LocalToolCatalog.CUSTOMER_QUERY, description = "查询本地客户摘要，只返回演示字段")
    public CustomerSummary queryCustomer(@ToolParam(description = "客户编号") String customerId) {
        if (!SAMPLE_CUSTOMER_ID.equals(customerId)) {
            throw new IllegalArgumentException("演示库中不存在该客户，仅支持 " + SAMPLE_CUSTOMER_ID);
        }
        return new CustomerSummary(customerId, ACTIVE_STATUS, "张三（本地演示数据）");
    }

    public record CustomerSummary(String customerId, String status, String name) {
    }

}
