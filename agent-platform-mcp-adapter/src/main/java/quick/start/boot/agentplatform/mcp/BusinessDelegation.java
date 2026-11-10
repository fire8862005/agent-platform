package quick.start.boot.agentplatform.mcp;

import java.util.Objects;
import java.util.function.Supplier;

/** 请求内的可信主体绑定；仅执行工具时解析业务凭据，发现工具不依赖凭据库。 */
record BusinessDelegation(Supplier<BusinessCredentials> credentials) {
    BusinessDelegation {
        Objects.requireNonNull(credentials, "Authenticated MCP credential supplier is required");
    }

    BusinessCredentials resolve() {
        return Objects.requireNonNull(credentials.get(), "Business credential supplier returned null");
    }

    @Override
    public String toString() {
        return "BusinessDelegation[REDACTED]";
    }
}
