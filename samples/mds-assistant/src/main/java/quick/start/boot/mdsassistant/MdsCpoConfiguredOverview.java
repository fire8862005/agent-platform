package quick.start.boot.mdsassistant;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import quick.start.boot.agentplatform.core.AgentQueryResult;
import quick.start.boot.agentplatform.core.BusinessQueryPlanExecutor.Plan;
import quick.start.boot.agentplatform.core.BusinessQueryPlanExecutor.Step;
import quick.start.boot.agentplatform.core.BusinessQueryPlanExecutor.ResultContext;
import static quick.start.boot.mdsassistant.MdsDetailProjections.*;

/** 只展开 CPO 操作实际配置的 LRCP、EDC Plan 和 Spec，不递归展开子对象。 */
final class MdsCpoConfiguredOverview {

    static final int MAX_REFERENCES = 10;

    private static final String CAPABILITY = MdsCapabilityCatalog.CPO_LRCP_EDC_OVERVIEW;

    private static final String SOURCE = MdsQueries.CPO_DETAIL_SOURCE + " + " + MdsQueries.LRCP_SOURCE + " + "
            + MdsQueries.EDC_PLAN_SOURCE + " + " + MdsQueries.EDC_SPEC_SOURCE;

    private MdsCpoConfiguredOverview() {
    }

    static Plan<String, DetailOverview> plan(MdsQueries queries, MdsObjectType.ResolvedObjectRef ref) {
        return new Plan<>(CAPABILITY,
                List.of(new Step<>("cpo", Set.of(), context -> internal(
                        queries.fetchCpoFlowReadModel(context.credential(), ref.queryIdent()).stream().toList())),
                        new Step<>("configured", Set.of("cpo"), context -> {
                            var parent = context.dependency("cpo");
                            if (parent.total() == 0)
                                return internal(List.of());
                            var cpo = MdsQueries.onlyRow(parent, MdsQueries.CpoFlowReadModel.class);
                            var references = references(cpo, queries.recipeVersionControl());
                            return internal(references.stream()
                                .map(reference -> read(queries, context.credential(), reference))
                                .toList());
                        })),
                MdsCpoConfiguredOverview::assemble);
    }

    private static AgentQueryResult<?> internal(List<?> rows) {
        return new AgentQueryResult<>(rows.size(), rows, SOURCE, CAPABILITY, "internal");
    }

    private static List<Reference> references(MdsQueries.CpoFlowReadModel cpo, boolean versioned) {
        var references = new LinkedHashSet<Reference>();
        for (var op : cpo.operations()) {
            add(references, Kind.LRCP, op.logicalRecipe(), versioned);
            add(references, Kind.PLAN, op.edcPlan(), versioned);
            add(references, Kind.SPEC, op.edcSpec(), versioned);
        }
        if (references.size() > MAX_REFERENCES) {
            throw new IllegalStateException("MDS CPO configured references exceed limit " + MAX_REFERENCES);
        }
        return List.copyOf(references);
    }

    private static void add(Set<Reference> references, Kind kind, String ident, boolean versioned) {
        if (ident.isBlank())
            return;
        try {
            var ref = kind.type.resolve(ident, versioned);
            references.add(new Reference(kind, ref.queryIdent()));
        }
        catch (MdsObjectType.InvalidIdentException error) {
            throw new IllegalStateException("MDS returned an invalid CPO configured reference", error);
        }
    }

    private static ConfiguredObject read(MdsQueries queries, String token, Reference reference) {
        var result = switch (reference.kind()) {
            case LRCP -> queries.lrcpDetail(token, reference.ident());
            case PLAN -> queries.edcPlanDetail(token, reference.ident());
            case SPEC -> queries.edcSpecDetail(token, reference.ident());
        };
        return new ConfiguredObject(reference,
                result.total() == 0 ? null : MdsQueries.onlyRow(result, DetailOverview.class));
    }

    private static AgentQueryResult<DetailOverview> assemble(ResultContext context) {
        var parent = context.dependency("cpo");
        if (parent.total() == 0)
            return MdsQueries.emptyDetail(SOURCE, CAPABILITY);
        return MdsQueries.singleDetail(
                project(MdsQueries.onlyRow(parent, MdsQueries.CpoFlowReadModel.class),
                        context.dependency("configured").rows().stream().map(ConfiguredObject.class::cast).toList()),
                SOURCE, CAPABILITY);
    }

    private static DetailOverview project(MdsQueries.CpoFlowReadModel cpo, List<ConfiguredObject> objects) {
        return withReferencedDetails(projectCpoFlowDetail(cpo, DEFAULT_SECTION_DISPLAY_LIMIT),
                objects.stream().map(item -> new ReferencedDetail(item.reference().label(), item.detail())).toList(),
                "配置关联对象总数", "CPO");
    }

    private enum Kind {

        LRCP(MdsObjectType.LRCP, "LRCP"), PLAN(MdsObjectType.EDC_PLAN, "EDC Plan"),
        SPEC(MdsObjectType.EDC_SPEC, "EDC Spec");

        private final MdsObjectType type;

        private final String label;

        Kind(MdsObjectType type, String label) {
            this.type = type;
            this.label = label;
        }

    }

    private record Reference(Kind kind, String ident) {
        String label() {
            return kind.label + " " + ident;
        }
    }

    private record ConfiguredObject(Reference reference, DetailOverview detail) {
    }

}
