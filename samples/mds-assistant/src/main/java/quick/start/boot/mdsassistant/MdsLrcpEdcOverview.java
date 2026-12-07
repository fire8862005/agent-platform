package quick.start.boot.mdsassistant;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import quick.start.boot.agentplatform.core.AgentQueryResult;
import quick.start.boot.agentplatform.core.BusinessQueryPlanExecutor.Plan;
import quick.start.boot.agentplatform.core.BusinessQueryPlanExecutor.Step;
import quick.start.boot.agentplatform.core.BusinessQueryPlanExecutor.ResultContext;
import static quick.start.boot.mdsassistant.MdsDetailProjections.*;

/** LRCP 固定关联读取；所有业务范围和展示规则留在样例层。 */
final class MdsLrcpEdcOverview {

    static final int MAX_REFERENCES = 10;

    private static final String SOURCE = MdsQueries.LRCP_SOURCE + " + " + MdsQueries.EDC_PLAN_SOURCE + " + "
            + MdsQueries.EDC_SPEC_SOURCE;

    private static final String CAPABILITY = MdsCapabilityCatalog.LRCP_EDC_OVERVIEW;

    private MdsLrcpEdcOverview() {
    }

    static Plan<String, DetailOverview> plan(MdsQueries queries, MdsObjectType.ResolvedObjectRef ref) {
        return new Plan<>(CAPABILITY, List.of(new Step<>("lrcp", Set.of(), context -> {
            var parent = queries.fetchLogicalRecipeReadModel(ref, context.credential());
            return internal(parent.stream().toList());
        }), new Step<>("edc", Set.of("lrcp"), context -> {
            var parent = context.dependency("lrcp");
            if (parent.total() == 0)
                return internal(List.of());
            var lrcp = MdsQueries.onlyRow(parent, MdsQueries.LogicalRecipeReadModel.class);
            var references = references(lrcp);
            var objects = references.stream().map(reference -> read(queries, context.credential(), reference)).toList();
            return internal(objects);
        })), MdsLrcpEdcOverview::assemble);
    }

    private static AgentQueryResult<?> internal(List<?> rows) {
        return new AgentQueryResult<>(rows.size(), rows, SOURCE, CAPABILITY, "internal");
    }

    private static List<Reference> references(MdsQueries.LogicalRecipeReadModel lrcp) {
        var references = new LinkedHashSet<Reference>();
        lrcp.defaultSets().forEach(setting -> add(references, MdsObjectType.EDC_PLAN, setting.edcPlanIdent()));
        lrcp.defaultSets().forEach(setting -> add(references, MdsObjectType.EDC_SPEC, setting.edcSpecIdent()));
        lrcp.specialSets().forEach(setting -> add(references, MdsObjectType.EDC_SPEC, setting.edcSpecIdent()));
        if (references.size() > MAX_REFERENCES) {
            throw new IllegalStateException("MDS LRCP EDC references exceed limit " + MAX_REFERENCES);
        }
        // 先验证完整关联集，避免读完部分对象后才发现后续关联非法。
        references.forEach(Reference::validate);
        return List.copyOf(references);
    }

    private static void add(Set<Reference> references, MdsObjectType type, String ident) {
        if (!ident.isBlank())
            references.add(new Reference(type, ident.strip()));
    }

    private static EdcObject read(MdsQueries queries, String token, Reference reference) {
        var result = reference.type() == MdsObjectType.EDC_PLAN ? queries.edcPlanDetail(token, reference.ident())
                : queries.edcSpecDetail(token, reference.ident());
        var detail = result.total() == 0 ? null : MdsQueries.onlyRow(result, DetailOverview.class);
        return new EdcObject(reference, detail);
    }

    private static AgentQueryResult<DetailOverview> assemble(ResultContext context) {
        var parent = context.dependency("lrcp");
        if (parent.total() == 0)
            return MdsQueries.emptyDetail(SOURCE, CAPABILITY);
        var lrcp = MdsQueries.onlyRow(parent, MdsQueries.LogicalRecipeReadModel.class);
        var base = projectLogicalRecipeDetail(lrcp, DEFAULT_SECTION_DISPLAY_LIMIT);
        var objects = context.dependency("edc")
            .rows()
            .stream()
            .map(EdcObject.class::cast)
            .map(item -> new ReferencedDetail(item.reference().label(), item.detail()))
            .toList();
        return MdsQueries.singleDetail(withReferencedDetails(base, objects, "EDC 关联对象总数", "LRCP"), SOURCE, CAPABILITY);
    }

    private record Reference(MdsObjectType type, String ident) {
        void validate() {
            try {
                type.resolve(ident, false);
            }
            catch (MdsObjectType.InvalidIdentException error) {
                throw new IllegalStateException("MDS returned an invalid EDC reference", error);
            }
        }

        String label() {
            return (type == MdsObjectType.EDC_PLAN ? "EDC Plan " : "EDC Spec ") + ident;
        }
    }

    private record EdcObject(Reference reference, DetailOverview detail) {
    }

}
