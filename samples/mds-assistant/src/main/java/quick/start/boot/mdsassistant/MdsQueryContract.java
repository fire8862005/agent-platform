package quick.start.boot.mdsassistant;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiFunction;
import java.util.regex.Pattern;
import quick.start.boot.agentplatform.core.AgentQueryResult;
import quick.start.boot.agentplatform.core.BusinessQueryCatalog.Capability;
import quick.start.boot.agentplatform.core.BusinessQueryCatalog.Parameter;
import quick.start.boot.agentplatform.core.BusinessQueryCatalog.ParameterSchema;

/** 仅供可信装配持有的完整业务契约；公开 Schema 与执行前校验从同一输入目标派生。 */
final class MdsQueryContract {

    private final Capability<String> capability;

    private final Shape shape;

    private final Target target;

    private final BiFunction<AgentQueryResult<?>, String, String> summarizer;

    private MdsQueryContract(String id, String description, Shape shape, Target target, List<String> hints,
            BiFunction<String, Map<String, String>, AgentQueryResult<?>> query,
            BiFunction<AgentQueryResult<?>, String, String> summarizer) {
        this.shape = Objects.requireNonNull(shape, "shape");
        this.target = Objects.requireNonNull(target, "target");
        this.summarizer = Objects.requireNonNull(summarizer, "summarizer");
        this.capability = new Capability<>(id, description, target.parameters(), hints, query);
    }

    static MdsQueryContract targeted(String id, String description, Shape shape, SingleTarget target,
            List<String> hints, BiFunction<String, String, AgentQueryResult<?>> query,
            BiFunction<AgentQueryResult<?>, String, String> summarizer) {
        Objects.requireNonNull(query, "query");
        if (shape == Shape.RELATED_REPORT)
            throw new IllegalArgumentException("related reports require a related target");
        return new MdsQueryContract(id, description, shape, target, hints,
                (token, arguments) -> query.apply(token, arguments.get("ident")), summarizer);
    }

    static MdsQueryContract related(String id, String description, RelatedTarget target, List<String> hints,
            BiFunction<String, Map<String, String>, AgentQueryResult<?>> query,
            BiFunction<AgentQueryResult<?>, String, String> summarizer) {
        return new MdsQueryContract(id, description, Shape.RELATED_REPORT, target, hints, query, summarizer);
    }

    static SingleTarget object(MdsObjectType type, String description) {
        return new ObjectTarget(type, description);
    }

    static SingleTarget identifier(String description) {
        return new IdentifierTarget(description);
    }

    static RelatedTarget relatedTarget(String typeDescription, String identDescription) {
        return new RelatedTarget(typeDescription, identDescription);
    }

    String id() {
        return capability.id();
    }

    Capability<String> capability() {
        return capability;
    }

    Shape shape() {
        return shape;
    }

    BiFunction<AgentQueryResult<?>, String, String> summarizer() {
        return summarizer;
    }

    void validate(Map<String, String> arguments, boolean recipeVersionControl) {
        target.validate(arguments, recipeVersionControl);
    }

    static String detailIdent(AgentQueryResult<?> data, String fallback) {
        if (!data.rows().isEmpty() && data.rows().getFirst() instanceof MdsDetailProjections.DetailOverview overview) {
            return overview.ident();
        }
        return fallback;
    }

    enum Shape {

        OBJECT_DETAIL(MdsCapabilityCatalog.KIND_SINGLE), OBJECT_LIST(MdsCapabilityCatalog.KIND_SINGLE),
        BOUNDED_HISTORY(MdsCapabilityCatalog.KIND_SINGLE), FIXED_COMPOSITE(MdsCapabilityCatalog.KIND_COMPOSITE),
        RELATED_REPORT(MdsCapabilityCatalog.KIND_CROSS_CUTTING);

        private final String kind;

        Shape(String kind) {
            this.kind = kind;
        }

        String kind() {
            return kind;
        }

    }

    sealed interface Target permits SingleTarget, RelatedTarget {

        List<Parameter> parameters();

        void validate(Map<String, String> arguments, boolean recipeVersionControl);

    }

    sealed interface SingleTarget extends Target permits ObjectTarget, IdentifierTarget {

    }

    private record ObjectTarget(MdsObjectType type, String description) implements SingleTarget {
        private ObjectTarget {
            Objects.requireNonNull(type, "type");
            Objects.requireNonNull(description, "description");
        }

        public List<Parameter> parameters() {
            return List.of(parameter(description, type.identSyntax()));
        }

        public void validate(Map<String, String> arguments, boolean recipeVersionControl) {
            type.resolve(arguments.get("ident"), recipeVersionControl);
        }
    }

    /** 流程 ID 查询整个版本集，不能当作某一版本对象解析。语法由公开参数 Schema 校验。 */
    private record IdentifierTarget(String description) implements SingleTarget {
        private IdentifierTarget {
            Objects.requireNonNull(description, "description");
        }

        public List<Parameter> parameters() {
            return List.of(parameter(description, MdsObjectType.IdentSyntax.PLAIN));
        }

        public void validate(Map<String, String> arguments, boolean recipeVersionControl) {
        }
    }

    record RelatedTarget(String typeDescription, String identDescription) implements Target {
        RelatedTarget {
            Objects.requireNonNull(typeDescription, "typeDescription");
            Objects.requireNonNull(identDescription, "identDescription");
        }

        public List<Parameter> parameters() {
            return List.of(
                    new Parameter("objectType", typeDescription, true,
                            Pattern.compile(MdsObjectType.RELATED_TYPE_REGEX),
                            ParameterSchema.stringEnum(MdsObjectType.RELATED_OBJECT_TYPES)),
                    parameter(identDescription, MdsObjectType.IdentSyntax.FLEXIBLE));
        }

        public void validate(Map<String, String> arguments, boolean recipeVersionControl) {
            MdsObjectType.requireRelatedType(arguments.get("objectType"))
                .resolve(arguments.get("ident"), recipeVersionControl);
        }
    }

    private static Parameter parameter(String description, MdsObjectType.IdentSyntax syntax) {
        return new Parameter("ident", description, true, Pattern.compile(syntax.format()),
                ParameterSchema.string("^" + syntax.format() + "$", 1, syntax.maxLength()));
    }

}
