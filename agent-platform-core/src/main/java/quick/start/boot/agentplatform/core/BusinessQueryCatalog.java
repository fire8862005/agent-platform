package quick.start.boot.agentplatform.core;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiFunction;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Dispatches allowlisted read operations using privileges resolved by the calling
 * application.
 */
public final class BusinessQueryCatalog<C> {

    private final List<Capability<C>> capabilities;

    private final Map<String, Capability<C>> byId;

    public BusinessQueryCatalog(List<Capability<C>> capabilities) {
        this.capabilities = List.copyOf(capabilities);
        this.byId = this.capabilities.stream().collect(Collectors.toUnmodifiableMap(Capability::id, value -> value));
    }

    public List<Capability<C>> capabilities() {
        return capabilities;
    }

    public List<CapabilityDescription> descriptions() {
        return capabilities.stream()
            .map(capability -> new CapabilityDescription(capability.id(), capability.description(),
                    capability.routingHints(),
                    capability.parameters()
                        .stream()
                        .map(parameter -> new ParameterDescription(parameter.name(), parameter.description(),
                                parameter.required()))
                        .toList()))
            .toList();
    }

    public String plannerDescription() {
        return descriptions().stream().map(BusinessQueryCatalog::plannerDescription).collect(Collectors.joining("\n"));
    }

    public AgentQueryResult<?> execute(Plan plan, Supplier<C> credential) {
        if (plan.capability() == null || !byId.containsKey(plan.capability())) {
            throw new InvalidPlan("UNKNOWN_CAPABILITY", "Unsupported capability");
        }
        var capability = byId.get(plan.capability());
        var arguments = new LinkedHashMap<String, String>();
        for (var parameter : capability.parameters()) {
            var value = plan.arguments().getOrDefault(parameter.name(), "").strip();
            if (value.isEmpty() && parameter.required()) {
                throw new InvalidPlan("MISSING_PARAMETER", parameter.description());
            }
            if (!value.isEmpty() && !parameter.format().matcher(value).matches()) {
                throw new InvalidPlan("INVALID_PARAMETER", parameter.description());
            }
            arguments.put(parameter.name(), value);
        }
        if (!arguments.keySet().containsAll(plan.arguments().keySet())) {
            throw new InvalidPlan("INVALID_PARAMETER", "Unexpected parameter");
        }
        return capability.handler().apply(credential.get(), Map.copyOf(arguments));
    }

    public record Plan(String capability, Map<String, String> arguments) {
        public Plan {
            arguments = Map.copyOf(arguments);
        }
    }

    public record Capability<C>(String id, String description, List<Parameter> parameters, List<String> routingHints,
            BiFunction<C, Map<String, String>, AgentQueryResult<?>> handler) {
        public Capability {
            Objects.requireNonNull(id);
            Objects.requireNonNull(description);
            Objects.requireNonNull(handler);
            parameters = List.copyOf(parameters);
            routingHints = List.copyOf(routingHints);
        }

        public static <C> Capability<C> singleParameter(String id, String description, Parameter parameter,
                List<String> routingHints, BiFunction<C, String, AgentQueryResult<?>> handler) {
            Objects.requireNonNull(parameter);
            Objects.requireNonNull(handler);
            return new Capability<>(id, description, List.of(parameter), routingHints,
                    (credential, arguments) -> handler.apply(credential, arguments.get(parameter.name())));
        }
    }

    public record Parameter(String name, String description, boolean required, Pattern format) {
        public Parameter {
            Objects.requireNonNull(name);
            Objects.requireNonNull(description);
            Objects.requireNonNull(format);
        }
    }

    public record CapabilityDescription(String id, String description, List<String> routingHints,
            List<ParameterDescription> parameters) {
        public CapabilityDescription {
            Objects.requireNonNull(id);
            Objects.requireNonNull(description);
            routingHints = List.copyOf(routingHints);
            parameters = List.copyOf(parameters);
        }
    }

    public record ParameterDescription(String name, String description, boolean required) {
        public ParameterDescription {
            Objects.requireNonNull(name);
            Objects.requireNonNull(description);
        }
    }

    private static String plannerDescription(CapabilityDescription capability) {
        var parameters = capability.parameters()
            .stream()
            .map(parameter -> parameter.name() + " (" + (parameter.required() ? "required" : "optional") + "): "
                    + parameter.description())
            .collect(Collectors.joining("; "));
        var routingHints = capability.routingHints().isEmpty() ? ""
                : "; routing hints: " + String.join("; ", capability.routingHints());
        return capability.id() + ": " + capability.description() + routingHints + "; parameters: "
                + (parameters.isEmpty() ? "none" : parameters);
    }

    public static final class InvalidPlan extends RuntimeException {

        private final String code;

        InvalidPlan(String code, String message) {
            super(message);
            this.code = code;
        }

        public String code() {
            return code;
        }

    }

}
