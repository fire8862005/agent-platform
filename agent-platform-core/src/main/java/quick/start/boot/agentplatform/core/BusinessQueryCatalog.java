package quick.start.boot.agentplatform.core;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 唯一受控只读能力目录：仅由可信启动装配持有，对外仅派生不含 handler 的只读描述快照与绑定 scope 的受限执行器。
 */
public final class BusinessQueryCatalog<C> {

    private final List<Capability<C>> capabilities;

    private final Map<String, Capability<C>> byId;

    private final List<CapabilityDescription> descriptions;

    private final java.util.function.Consumer<Plan> validateDomain;

    public BusinessQueryCatalog(List<Capability<C>> capabilities) {
        this(capabilities, plan -> {
        });
    }

    public BusinessQueryCatalog(List<Capability<C>> capabilities, java.util.function.Consumer<Plan> validateDomain) {
        this.validateDomain = Objects.requireNonNull(validateDomain, "validateDomain");
        this.capabilities = List.copyOf(Objects.requireNonNull(capabilities, "capabilities"));
        this.byId = this.capabilities.stream().collect(Collectors.toUnmodifiableMap(Capability::id, value -> value));
        this.descriptions = this.capabilities.stream().map(BusinessQueryCatalog::toDescription).toList();
    }

    public List<CapabilityDescription> descriptions() {
        return descriptions;
    }

    public PlannerBusinessQueryExecutor<C> plannerExecutor() {
        return (plan, rendered, credential) -> {
            Objects.requireNonNull(plan, "plan");
            Objects.requireNonNull(credential, "credential");
            if (rendered == null) {
                throw new InvalidPlan("UNKNOWN_CAPABILITY", "Unsupported capability");
            }
            return executeScoped(plan, rendered::contains, credential);
        };
    }

    public ScopedBusinessQueryExecutor<C> exposedExecutor(Set<String> exposedCapabilityIds) {
        Objects.requireNonNull(exposedCapabilityIds, "exposedCapabilityIds");
        var frozen = new LinkedHashSet<String>();
        for (var id : exposedCapabilityIds) {
            if (id == null || id.isBlank()) {
                throw new IllegalArgumentException("exposed capability id must not be blank");
            }
            if (!byId.containsKey(id)) {
                throw new IllegalArgumentException("unknown exposed capability id: " + id);
            }
            frozen.add(id);
        }
        Set<String> allowedIds = Set.copyOf(frozen);
        List<CapabilityDescription> exposedDescriptions = descriptions.stream()
            .filter(description -> allowedIds.contains(description.id()))
            .toList();
        return new ScopedBusinessQueryExecutor<>() {
            @Override
            public List<CapabilityDescription> descriptions() {
                return exposedDescriptions;
            }

            @Override
            public AgentQueryResult<?> execute(Plan plan, Supplier<C> credential) {
                Objects.requireNonNull(plan, "plan");
                Objects.requireNonNull(credential, "credential");
                return executeScoped(plan, allowedIds::contains, credential);
            }
        };
    }

    private AgentQueryResult<?> executeScoped(Plan plan, Predicate<String> inScope, Supplier<C> credential) {
        if (plan.capability() == null || !inScope.test(plan.capability()) || !byId.containsKey(plan.capability())) {
            throw new InvalidPlan("UNKNOWN_CAPABILITY", "Unsupported capability");
        }
        var capability = byId.get(plan.capability());
        var arguments = validateArguments(capability, plan.arguments());
        validateDomain.accept(new Plan(plan.capability(), arguments));
        return capability.handler().apply(credential.get(), arguments);
    }

    private static <C> Map<String, String> validateArguments(Capability<C> capability,
            Map<String, String> rawArguments) {
        var arguments = new LinkedHashMap<String, String>();
        for (var parameter : capability.parameters()) {
            var value = rawArguments.getOrDefault(parameter.name(), "").strip();
            if (value.isEmpty() && parameter.required()) {
                throw new InvalidPlan("MISSING_PARAMETER", parameter.description());
            }
            if (!value.isEmpty()
                    && (!parameter.format().matcher(value).matches() || !matchesSchema(parameter.schema(), value))) {
                throw new InvalidPlan("INVALID_PARAMETER", parameter.description());
            }
            arguments.put(parameter.name(), value);
        }
        if (!arguments.keySet().containsAll(rawArguments.keySet())) {
            throw new InvalidPlan("INVALID_PARAMETER", "Unexpected parameter");
        }
        return Map.copyOf(arguments);
    }

    private static boolean matchesSchema(ParameterSchema schema, String value) {
        if (!schema.allowedValues().isEmpty() && !schema.allowedValues().contains(value)) {
            return false;
        }
        if (schema.minLength() != null && value.length() < schema.minLength()) {
            return false;
        }
        if (schema.maxLength() != null && value.length() > schema.maxLength()) {
            return false;
        }
        return schema.pattern() == null || Pattern.matches(schema.pattern(), value);
    }

    private static <C> CapabilityDescription toDescription(Capability<C> capability) {
        return new CapabilityDescription(capability.id(), capability.description(), capability.routingHints(),
                capability.parameters()
                    .stream()
                    .map(parameter -> new ParameterDescription(parameter.name(), parameter.description(),
                            parameter.required(), parameter.schema()))
                    .toList());
    }

    public record Plan(String capability, Map<String, String> arguments) {
        public Plan {
            arguments = arguments == null ? Map.of() : Map.copyOf(arguments);
        }
    }

    /** 装配期能力注册定义；不向外部公开 handler 访问器。 */
    public static final class Capability<C> {

        private final String id;

        private final String description;

        private final List<Parameter> parameters;

        private final List<String> routingHints;

        private final BiFunction<C, Map<String, String>, AgentQueryResult<?>> handler;

        public Capability(String id, String description, List<Parameter> parameters, List<String> routingHints,
                BiFunction<C, Map<String, String>, AgentQueryResult<?>> handler) {
            if (id == null || id.isBlank()) {
                throw new IllegalArgumentException("capability id must not be blank");
            }
            this.id = id;
            this.description = Objects.requireNonNull(description, "description");
            this.parameters = List.copyOf(Objects.requireNonNull(parameters, "parameters"));
            this.routingHints = List.copyOf(Objects.requireNonNull(routingHints, "routingHints"));
            this.handler = Objects.requireNonNull(handler, "handler");
        }

        public static <C> Capability<C> singleParameter(String id, String description, Parameter parameter,
                List<String> routingHints, BiFunction<C, String, AgentQueryResult<?>> handler) {
            Objects.requireNonNull(parameter, "parameter");
            Objects.requireNonNull(handler, "handler");
            return new Capability<>(id, description, List.of(parameter), routingHints,
                    (credential, arguments) -> handler.apply(credential, arguments.get(parameter.name())));
        }

        public String id() {
            return id;
        }

        public String description() {
            return description;
        }

        public List<Parameter> parameters() {
            return parameters;
        }

        public List<String> routingHints() {
            return routingHints;
        }

        BiFunction<C, Map<String, String>, AgentQueryResult<?>> handler() {
            return handler;
        }

    }

    /** 协议无关的参数输入约束元数据；当前执行链仅承载字符串参数，不假定任意 Java 正则均可无损映射为 JSON Schema。 */
    public record ParameterSchema(String type, String pattern, List<String> allowedValues, Integer minLength,
            Integer maxLength) {

        public ParameterSchema {
            if (!"string".equals(type)) {
                throw new IllegalArgumentException(
                        "Only 'string' parameter schema type is currently supported: " + type);
            }
            if (pattern != null && pattern.isBlank()) {
                throw new IllegalArgumentException("parameter schema pattern must not be blank");
            }
            allowedValues = allowedValues == null ? List.of() : List.copyOf(allowedValues);
            if (minLength != null && minLength < 0) {
                throw new IllegalArgumentException("minLength must not be negative");
            }
            if (maxLength != null && maxLength < 0) {
                throw new IllegalArgumentException("maxLength must not be negative");
            }
            if (minLength != null && maxLength != null && minLength > maxLength) {
                throw new IllegalArgumentException("minLength must not exceed maxLength");
            }
        }

        public static ParameterSchema string() {
            return new ParameterSchema("string", null, List.of(), null, null);
        }

        public static ParameterSchema string(String pattern, Integer minLength, Integer maxLength) {
            return new ParameterSchema("string", pattern, List.of(), minLength, maxLength);
        }

        public static ParameterSchema stringEnum(List<String> allowedValues) {
            return new ParameterSchema("string", null, allowedValues, null, null);
        }

    }

    public record Parameter(String name, String description, boolean required, Pattern format, ParameterSchema schema) {

        public Parameter {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(description, "description");
            Objects.requireNonNull(format, "format");
            schema = schema == null ? ParameterSchema.string() : schema;
        }

        public Parameter(String name, String description, boolean required, Pattern format) {
            this(name, description, required, format, ParameterSchema.string());
        }

    }

    public record CapabilityDescription(String id, String description, List<String> routingHints,
            List<ParameterDescription> parameters) {
        public CapabilityDescription {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(description, "description");
            routingHints = List.copyOf(routingHints);
            parameters = List.copyOf(parameters);
        }
    }

    public record ParameterDescription(String name, String description, boolean required, ParameterSchema schema) {

        public ParameterDescription {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(description, "description");
            schema = schema == null ? ParameterSchema.string() : schema;
        }

        public ParameterDescription(String name, String description, boolean required) {
            this(name, description, required, ParameterSchema.string());
        }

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
