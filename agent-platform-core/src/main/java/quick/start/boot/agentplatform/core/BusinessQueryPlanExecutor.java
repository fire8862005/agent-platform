package quick.start.boot.agentplatform.core;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Executes application-declared read plans whose steps exchange structured query results.
 */
public final class BusinessQueryPlanExecutor<C> {

    private final Clock clock;

    public BusinessQueryPlanExecutor() {
        this(Clock.systemUTC());
    }

    public BusinessQueryPlanExecutor(Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public <R> AgentQueryResult<R> execute(Plan<C, R> plan, Map<String, String> arguments, Supplier<C> credential) {
        return executeInternal(plan, arguments, credential, null);
    }

    public <R> AgentQueryResult<R> execute(Plan<C, R> plan, Map<String, String> arguments, Supplier<C> credential,
            Duration timeout) {
        Objects.requireNonNull(timeout, "timeout");
        if (timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("plan timeout must be positive");
        }
        return execute(plan, arguments, credential, clock.instant().plus(timeout));
    }

    public <R> AgentQueryResult<R> execute(Plan<C, R> plan, Map<String, String> arguments, Supplier<C> credential,
            Instant deadline) {
        Objects.requireNonNull(deadline, "deadline");
        return executeInternal(plan, arguments, credential, deadline);
    }

    private <R> AgentQueryResult<R> executeInternal(Plan<C, R> plan, Map<String, String> arguments,
            Supplier<C> credential, Instant deadline) {
        Objects.requireNonNull(plan, "plan");
        var input = Map.copyOf(Objects.requireNonNull(arguments, "arguments"));
        Objects.requireNonNull(credential, "credential");
        checkDeadline(plan.id(), null, deadline);
        C currentCredential = credential.get();
        var completed = new LinkedHashMap<String, AgentQueryResult<?>>();
        for (var step : plan.steps()) {
            checkDeadline(plan.id(), step.id(), deadline);
            var dependencies = new LinkedHashMap<String, AgentQueryResult<?>>();
            step.dependencies().forEach(id -> dependencies.put(id, completed.get(id)));
            var context = new StepContext<>(currentCredential, input, Map.copyOf(dependencies), deadline, clock);
            var result = Objects.requireNonNull(step.query().apply(context), "query step returned null");
            checkDeadline(plan.id(), step.id(), deadline);
            completed.put(step.id(), result);
        }
        var results = new ResultContext(plan.id(), input, Map.copyOf(completed));
        var assembled = Objects.requireNonNull(plan.assembler().apply(results), "result assembler returned null");
        checkDeadline(plan.id(), "assembler", deadline);
        return assembled;
    }

    private void checkDeadline(String planId, String stepId, Instant deadline) {
        if (deadline != null && !clock.instant().isBefore(deadline)) {
            throw new PlanDeadlineExceededException(planId, stepId, deadline);
        }
    }

    public record Plan<C, R>(String id, List<Step<C>> steps, Function<ResultContext, AgentQueryResult<R>> assembler) {

        public Plan {
            if (id == null || id.isBlank()) {
                throw new IllegalArgumentException("plan id must not be blank");
            }
            steps = List.copyOf(Objects.requireNonNull(steps, "steps"));
            Objects.requireNonNull(assembler, "assembler");
            validateSteps(steps);
        }

        private static void validateSteps(List<? extends Step<?>> steps) {
            if (steps.isEmpty()) {
                throw new IllegalArgumentException("plan must contain at least one step");
            }
            var available = new LinkedHashSet<String>();
            for (var step : steps) {
                if (available.contains(step.id())) {
                    throw new IllegalArgumentException("duplicate plan step: " + step.id());
                }
                if (!available.containsAll(step.dependencies())) {
                    var unresolved = new LinkedHashSet<>(step.dependencies());
                    unresolved.removeAll(available);
                    throw new IllegalArgumentException("plan step has unresolved dependencies: " + unresolved);
                }
                available.add(step.id());
            }
        }

    }

    public record Step<C>(String id, Set<String> dependencies, Function<StepContext<C>, AgentQueryResult<?>> query) {

        public Step {
            if (id == null || id.isBlank()) {
                throw new IllegalArgumentException("step id must not be blank");
            }
            dependencies = Set.copyOf(Objects.requireNonNull(dependencies, "dependencies"));
            Objects.requireNonNull(query, "query");
        }

    }

    public record StepContext<C>(C credential, Map<String, String> arguments,
            Map<String, AgentQueryResult<?>> dependencies, Instant deadline, Clock clock) {

        public StepContext {
            arguments = Map.copyOf(Objects.requireNonNull(arguments, "arguments"));
            dependencies = Map.copyOf(Objects.requireNonNull(dependencies, "dependencies"));
            clock = clock == null ? Clock.systemUTC() : clock;
        }

        public StepContext(C credential, Map<String, String> arguments, Map<String, AgentQueryResult<?>> dependencies) {
            this(credential, arguments, dependencies, null, Clock.systemUTC());
        }

        public AgentQueryResult<?> dependency(String id) {
            return requireResult(dependencies, id, "step dependency");
        }

        public Optional<Duration> remainingTime() {
            if (deadline == null) {
                return Optional.empty();
            }
            var remaining = Duration.between(clock.instant(), deadline);
            return Optional.of(remaining.isNegative() ? Duration.ZERO : remaining);
        }

    }

    public record ResultContext(String planId, Map<String, String> arguments,
            Map<String, AgentQueryResult<?>> results) {

        public ResultContext {
            if (planId == null || planId.isBlank()) {
                throw new IllegalArgumentException("plan id must not be blank");
            }
            arguments = Map.copyOf(Objects.requireNonNull(arguments, "arguments"));
            results = Map.copyOf(Objects.requireNonNull(results, "results"));
        }

        public AgentQueryResult<?> dependency(String id) {
            return requireResult(results, id, "plan result");
        }

    }

    public static final class PlanDeadlineExceededException extends RuntimeException {

        private final String planId;

        private final String stepId;

        private final Instant deadline;

        public PlanDeadlineExceededException(String planId, String stepId, Instant deadline) {
            super("Query plan " + planId + (stepId == null ? "" : " step " + stepId) + " exceeded deadline "
                    + deadline);
            this.planId = planId;
            this.stepId = stepId;
            this.deadline = deadline;
        }

        public String planId() {
            return planId;
        }

        public String stepId() {
            return stepId;
        }

        public Instant deadline() {
            return deadline;
        }

    }

    private static AgentQueryResult<?> requireResult(Map<String, AgentQueryResult<?>> map, String id, String label) {
        var result = map.get(id);
        if (result == null) {
            throw new IllegalArgumentException(label + " is unavailable: " + id);
        }
        return result;
    }

}
