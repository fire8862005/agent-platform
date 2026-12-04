package quick.start.boot.agentplatform.core;

import java.util.function.Supplier;

/** Planner 路径受控执行器：每次执行必须绑定框架预算渲染产生的 {@link RenderedCandidates}。 */
public interface PlannerBusinessQueryExecutor<C> {

    AgentQueryResult<?> execute(BusinessQueryCatalog.Plan plan, RenderedCandidates rendered, Supplier<C> credential);

}
