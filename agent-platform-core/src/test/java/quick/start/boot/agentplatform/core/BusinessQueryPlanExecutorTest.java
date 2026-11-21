package quick.start.boot.agentplatform.core;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BusinessQueryPlanExecutorTest {

    @Test
    void runsDeclaredDependenciesWithOneCredentialAndAssemblesTheBusinessResult() {
        var credentialReads = new AtomicInteger();
        var executor = new BusinessQueryPlanExecutor<String>();
        var plan = new BusinessQueryPlanExecutor.Plan<String, String>("orders.overview", List.of(
                new BusinessQueryPlanExecutor.Step<>("order", Set.of(),
                        context -> new AgentQueryResult<>(1,
                                List.of(context.credential() + ":" + context.arguments().get("ident")), "orders",
                                "orders.detail", "detail")),
                new BusinessQueryPlanExecutor.Step<>("lines", Set.of("order"), context -> {
                    var order = context.dependency("order").rows().getFirst();
                    return new AgentQueryResult<>(1, List.of(order + ":line-1"), "order-lines", "lines.list", "table");
                })),
                results -> new AgentQueryResult<>(results.dependency("lines").total(),
                        results.dependency("lines").rows().stream().map(String.class::cast).toList(),
                        "orders + order-lines", results.planId(), "table"));

        var result = executor.execute(plan, Map.of("ident", "O12"), () -> {
            credentialReads.incrementAndGet();
            return "calling-user";
        });

        assertThat(result.capability()).isEqualTo("orders.overview");
        assertThat(result.rows()).containsExactly("calling-user:O12:line-1");
        assertThat(credentialReads).hasValue(1);
    }

    @Test
    void invalidDependencyGraphsAreRejectedWhenThePlanIsDeclared() {
        assertThatThrownBy(
                () -> new BusinessQueryPlanExecutor.Plan<>(
                        "invalid", List.of(
                                new BusinessQueryPlanExecutor.Step<>("lines", Set.of("order"),
                                        context -> new AgentQueryResult<>(0, List.of(), "lines", "lines.list",
                                                "table")),
                                new BusinessQueryPlanExecutor.Step<>("order", Set.of(),
                                        context -> new AgentQueryResult<>(0, List.of(), "orders", "orders.detail",
                                                "detail"))),
                        results -> new AgentQueryResult<>(0, List.of(), "orders", "invalid", "table")))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("order");

        assertThatThrownBy(
                () -> new BusinessQueryPlanExecutor.Plan<>(
                        "duplicate", List.of(
                                new BusinessQueryPlanExecutor.Step<>("order", Set.of(),
                                        context -> new AgentQueryResult<>(0, List.of(), "orders", "orders.detail",
                                                "detail")),
                                new BusinessQueryPlanExecutor.Step<>("order", Set.of(),
                                        context -> new AgentQueryResult<>(0, List.of(), "orders", "orders.detail",
                                                "detail"))),
                        results -> new AgentQueryResult<>(0, List.of(), "orders", "duplicate", "table")))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("order");

        assertThatThrownBy(() -> new BusinessQueryPlanExecutor.Plan<>("self-dependent",
                List.of(new BusinessQueryPlanExecutor.Step<>("order", Set.of("order"),
                        context -> new AgentQueryResult<>(0, List.of(), "orders", "orders.detail", "detail"))),
                results -> new AgentQueryResult<>(0, List.of(), "orders", "self-dependent", "table")))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("order");
    }

    @Test
    void failedStepsStopThePlanBeforeLaterQueriesRun() {
        var laterStepRuns = new AtomicInteger();
        var plan = new BusinessQueryPlanExecutor.Plan<String, String>("orders.overview",
                List.of(new BusinessQueryPlanExecutor.Step<>("order", Set.of(), context -> {
                    throw new IllegalStateException("query failed");
                }), new BusinessQueryPlanExecutor.Step<>("lines", Set.of("order"), context -> {
                    laterStepRuns.incrementAndGet();
                    return new AgentQueryResult<>(0, List.of(), "lines", "lines.list", "table");
                })), results -> new AgentQueryResult<>(0, List.of(), "orders", "orders.overview", "table"));

        assertThatThrownBy(() -> new BusinessQueryPlanExecutor<String>().execute(plan, Map.of(), () -> "user"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("query failed");
        assertThat(laterStepRuns).hasValue(0);
    }

}
