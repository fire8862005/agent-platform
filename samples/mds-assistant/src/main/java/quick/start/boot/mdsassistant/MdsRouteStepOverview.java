package quick.start.boot.mdsassistant;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import quick.start.boot.agentplatform.core.AgentQueryResult;
import quick.start.boot.agentplatform.core.BusinessQueryPlanExecutor.Plan;
import quick.start.boot.agentplatform.core.BusinessQueryPlanExecutor.Step;
import quick.start.boot.agentplatform.core.BusinessQueryPlanExecutor.ResultContext;
import static quick.start.boot.mdsassistant.MdsDetailProjections.*;

/** Route 的固定步骤关联查询；不沿默认配方或 EDC 引用继续展开。 */
final class MdsRouteStepOverview {

    static final int MAX_STEP_IDENTS = 50;

    private static final String CAPABILITY = MdsCapabilityCatalog.ROUTE_STEP_OVERVIEW;

    private static final String SOURCE = MdsQueries.ROUTE_SOURCE + " + " + MdsQueries.STEP_SOURCE;

    private MdsRouteStepOverview() {
    }

    static Plan<String, DetailOverview> plan(MdsQueries queries, MdsObjectType.ResolvedObjectRef ref) {
        return new Plan<>(
                CAPABILITY, List.of(
                        new Step<>("route", Set.of(),
                                context -> internal(
                                        queries.fetchRouteReadModel(ref, context.credential()).stream().toList())),
                        new Step<>("steps", Set.of("route"), context -> {
                            var parent = context.dependency("route");
                            if (parent.total() == 0)
                                return internal(List.of());
                            var route = MdsQueries.onlyRow(parent, MdsQueries.RouteReadModel.class);
                            return internal(queries.fetchStepMasters(context.credential(), stepIdents(route)));
                        })),
                MdsRouteStepOverview::assemble);
    }

    private static AgentQueryResult<?> internal(List<?> rows) {
        return new AgentQueryResult<>(rows.size(), rows, SOURCE, CAPABILITY, "internal");
    }

    private static List<String> stepIdents(MdsQueries.RouteReadModel route) {
        var idents = route.operations()
            .stream()
            .map(MdsQueries.RouteOperation::stepIdent)
            .map(String::strip)
            .filter(ident -> !ident.isBlank())
            .distinct()
            .toList();
        if (idents.size() > MAX_STEP_IDENTS) {
            throw new IllegalStateException("MDS Route step references exceed limit " + MAX_STEP_IDENTS);
        }
        idents.forEach(MdsRouteStepOverview::validateStepIdent);
        return idents;
    }

    private static void validateStepIdent(String ident) {
        try {
            MdsObjectType.STEP.resolve(ident, false);
        }
        catch (MdsObjectType.InvalidIdentException error) {
            throw new IllegalStateException("MDS returned an invalid Route step reference", error);
        }
    }

    private static AgentQueryResult<DetailOverview> assemble(ResultContext context) {
        var parent = context.dependency("route");
        if (parent.total() == 0)
            return MdsQueries.emptyDetail(SOURCE, CAPABILITY);
        var route = MdsQueries.onlyRow(parent, MdsQueries.RouteReadModel.class);
        var steps = MdsQueries.indexSteps(context.dependency("steps"));
        return MdsQueries.singleDetail(project(route, steps), SOURCE, CAPABILITY);
    }

    private static DetailOverview project(MdsQueries.RouteReadModel route, Map<String, MdsQueries.StepMaster> steps) {
        var joined = route.operations().stream().map(op -> new Joined(op, steps.get(op.stepIdent().strip()))).toList();
        long linked = joined.stream().filter(item -> item.step() != null).count();
        long unconfigured = joined.stream().filter(item -> item.operation().stepIdent().isBlank()).count();
        var base = projectRouteDetail(route, DEFAULT_SECTION_DISPLAY_LIMIT);
        var fields = new ArrayList<>(base.fields());
        fields.add(new Field("已关联步骤操作数", String.valueOf(linked)));
        fields.add(new Field("未配置步骤操作数", String.valueOf(unconfigured)));
        fields.add(new Field("未返回步骤操作数", String.valueOf(joined.size() - linked - unconfigured)));
        var columns = List.of(new Column("操作号", "operationNo"), new Column("步骤标识", "stepIdent"),
                new Column("描述", "description"), new Column("步骤名称", "stepName"), new Column("能力", "capability"),
                new Column("步骤类型", "stepType"), new Column("步骤部署状态", "state"), new Column("关联状态", "linkStatus"),
                new Column("Logical Recipe", "logicalRecipe"), new Column("EDC Plan", "edcPlan"),
                new Column("EDC Spec", "edcSpec"));
        var section = buildSection("路径操作与步骤主数据", joined, DEFAULT_SECTION_DISPLAY_LIMIT, columns,
                MdsRouteStepOverview::joinedRow, "该路径暂无操作记录。");
        return new DetailOverview(route.ident(), fields, List.of(section), List.of());
    }

    private static Map<String, Object> joinedRow(Joined joined) {
        var op = joined.operation();
        var step = joined.step() == null ? new MdsQueries.StepMaster("", "", "", "", "", "") : joined.step();
        return row("operationNo", op.operationNo(), "stepIdent", op.stepIdent(), "description", op.description(),
                "stepName", step.stepName(), "capability", step.capability(), "stepType", step.type(), "state",
                step.state(), "linkStatus", joined.linkStatus(), "logicalRecipe", op.logicalRecipe(), "edcPlan",
                op.edcPlan(), "edcSpec", op.edcSpec());
    }

    private record Joined(MdsQueries.RouteOperation operation, MdsQueries.StepMaster step) {
        String linkStatus() {
            if (operation.stepIdent().isBlank())
                return "未配置步骤";
            return step == null ? "未返回步骤" : "已关联";
        }
    }

}
