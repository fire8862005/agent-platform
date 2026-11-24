package quick.start.boot.agentplatform.core;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Executes application-declared read plans whose steps exchange structured query results.
 */
public final class BusinessQueryPlanExecutor<C> {

    public <R> AgentQueryResult<R> execute(Plan<C, R> plan, Map<String, String> arguments, Supplier<C> credential) {
        Objects.requireNonNull(plan, "plan");
        var input = Map.copyOf(Objects.requireNonNull(arguments, "arguments"));
        C currentCredential = Objects.requireNonNull(credential, "credential").get();
        var completed = new LinkedHashMap<String, AgentQueryResult<?>>();
        for (var step : plan.steps()) {
            var dependencies = new LinkedHashMap<String, AgentQueryResult<?>>();
            step.dependencies().forEach(id -> dependencies.put(id, completed.get(id)));
            var context = new StepContext<>(currentCredential, input, Map.copyOf(dependencies));
            var result = Objects.requireNonNull(step.query().apply(context), "query step returned null");
            completed.put(step.id(), result);
        }
        var results = new ResultContext(plan.id(), input, Map.copyOf(completed));
        return Objects.requireNonNull(plan.assembler().apply(results), "result assembler returned null");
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
            Map<String, AgentQueryResult<?>> dependencies) {

        public StepContext {
            arguments = Map.copyOf(Objects.requireNonNull(arguments, "arguments"));
            dependencies = Map.copyOf(Objects.requireNonNull(dependencies, "dependencies"));
        }

        public AgentQueryResult<?> dependency(String id) {
            return requireResult(dependencies, id, "step dependency");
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

    private static AgentQueryResult<?> requireResult(Map<String, AgentQueryResult<?>> map, String id, String label) {
        var result = map.get(id);
        if (result == null) {
            throw new IllegalArgumentException(label + " is unavailable: " + id);
        }
        return result;
    }

}
