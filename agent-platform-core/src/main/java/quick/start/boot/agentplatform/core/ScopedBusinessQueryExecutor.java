package quick.start.boot.agentplatform.core;

import java.util.List;
import java.util.function.Supplier;

/** 固定暴露子集受控执行器（如 MCP server）：装配期冻结可见描述与可执行能力范围。 */
public interface ScopedBusinessQueryExecutor<C> {

    List<BusinessQueryCatalog.CapabilityDescription> descriptions();

    AgentQueryResult<?> execute(BusinessQueryCatalog.Plan plan, Supplier<C> credential);

}
