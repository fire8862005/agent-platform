package quick.start.boot.agentplatform.core;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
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

    @Test
    void propagatesShrinkingRemainingBudgetAcrossStepsAndFailsClosedWhenDeadlineExpires() {
        var clock = new MutableClock(Instant.parse("2026-12-03T10:00:00Z"));
        var executor = new BusinessQueryPlanExecutor<String>(clock);
        var observedBudgets = new ArrayList<Duration>();
        var plan = new BusinessQueryPlanExecutor.Plan<String, String>("orders.overview",
                List.of(new BusinessQueryPlanExecutor.Step<>("order", Set.of(), context -> {
                    observedBudgets.add(context.remainingTime().orElseThrow());
                    clock.advance(Duration.ofMillis(400));
                    return new AgentQueryResult<>(1, List.of("O12"), "orders", "orders.detail", "detail");
                }), new BusinessQueryPlanExecutor.Step<>("lines", Set.of("order"), context -> {
                    observedBudgets.add(context.remainingTime().orElseThrow());
                    clock.advance(Duration.ofMillis(300));
                    return new AgentQueryResult<>(1, List.of("L1"), "lines", "lines.list", "table");
                })), results -> new AgentQueryResult<>(1, List.of("ok"), "orders", "orders.overview", "table"));

        var result = executor.execute(plan, Map.of(), () -> "user", Duration.ofSeconds(1));
        assertThat(result.rows()).containsExactly("ok");
        assertThat(observedBudgets).containsExactly(Duration.ofMillis(1000), Duration.ofMillis(600));

        // When step 1 exhausts the total deadline, step 2 and assembler must never run.
        var step2Runs = new AtomicInteger();
        var assemblerRuns = new AtomicInteger();
        var overrunPlan = new BusinessQueryPlanExecutor.Plan<String, String>("orders.overview",
                List.of(new BusinessQueryPlanExecutor.Step<>("order", Set.of(), context -> {
                    clock.advance(Duration.ofMillis(1000));
                    return new AgentQueryResult<>(1, List.of("O12"), "orders", "orders.detail", "detail");
                }), new BusinessQueryPlanExecutor.Step<>("lines", Set.of("order"), context -> {
                    step2Runs.incrementAndGet();
                    return new AgentQueryResult<>(0, List.of(), "lines", "lines.list", "table");
                })), results -> {
                    assemblerRuns.incrementAndGet();
                    return new AgentQueryResult<>(0, List.of(), "orders", "orders.overview", "table");
                });

        assertThatThrownBy(() -> executor.execute(overrunPlan, Map.of(), () -> "user", Duration.ofMillis(500)))
            .isInstanceOf(BusinessQueryPlanExecutor.PlanDeadlineExceededException.class)
            .extracting(error -> ((BusinessQueryPlanExecutor.PlanDeadlineExceededException) error).stepId())
            .isEqualTo("order");
        assertThat(step2Runs).hasValue(0);
        assertThat(assemblerRuns).hasValue(0);
    }

    @Test
    void expiredDeadlineOrNonPositiveTimeoutRejectsBeforeCredentialAcquisition() {
        var clock = new MutableClock(Instant.parse("2026-12-03T10:00:00Z"));
        var executor = new BusinessQueryPlanExecutor<String>(clock);
        var credentialReads = new AtomicInteger();
        var plan = new BusinessQueryPlanExecutor.Plan<String, String>("orders.overview",
                List.of(new BusinessQueryPlanExecutor.Step<>("order", Set.of(),
                        context -> new AgentQueryResult<>(0, List.of(), "orders", "orders.detail", "detail"))),
                results -> new AgentQueryResult<>(0, List.of(), "orders", "orders.overview", "table"));

        assertThatThrownBy(() -> executor.execute(plan, Map.of(), () -> {
            credentialReads.incrementAndGet();
            return "user";
        }, Duration.ZERO)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> executor.execute(plan, Map.of(), () -> {
            credentialReads.incrementAndGet();
            return "user";
        }, Instant.parse("2026-12-03T10:00:00Z")))
            .isInstanceOf(BusinessQueryPlanExecutor.PlanDeadlineExceededException.class);
        assertThat(credentialReads).hasValue(0);
    }

    @Test
    void assemblerExceedingDeadlineFailsClosedBeforeReturningResult() {
        var clock = new MutableClock(Instant.parse("2026-12-03T10:00:00Z"));
        var executor = new BusinessQueryPlanExecutor<String>(clock);
        var plan = new BusinessQueryPlanExecutor.Plan<String, String>("orders.overview",
                List.of(new BusinessQueryPlanExecutor.Step<>("order", Set.of(), context -> {
                    clock.advance(Duration.ofMillis(200));
                    return new AgentQueryResult<>(1, List.of("O12"), "orders", "orders.detail", "detail");
                })), results -> {
                    clock.advance(Duration.ofMillis(400));
                    return new AgentQueryResult<>(1, List.of("assembled"), "orders", "orders.overview", "detail");
                });

        assertThatThrownBy(() -> executor.execute(plan, Map.of(), () -> "user", Duration.ofMillis(500)))
            .isInstanceOf(BusinessQueryPlanExecutor.PlanDeadlineExceededException.class)
            .extracting(error -> ((BusinessQueryPlanExecutor.PlanDeadlineExceededException) error).stepId())
            .isEqualTo("assembler");
    }

    private static final class MutableClock extends Clock {

        private final AtomicReference<Instant> now;

        MutableClock(Instant initial) {
            this.now = new AtomicReference<>(initial);
        }

        void advance(Duration delta) {
            now.updateAndGet(current -> current.plus(delta));
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now.get();
        }

    }

}
