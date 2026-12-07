package quick.start.boot.mdsassistant;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import quick.start.boot.agentplatform.core.AgentQueryResult;
import quick.start.boot.agentplatform.core.BusinessQueryPlanExecutor.Plan;
import quick.start.boot.agentplatform.core.BusinessQueryPlanExecutor.ResultContext;
import quick.start.boot.agentplatform.core.BusinessQueryPlanExecutor.Step;
import tools.jackson.databind.JsonNode;
import static quick.start.boot.mdsassistant.MdsDetailProjections.*;

/** CN 绑定对象的一层影响面；完整引用集先校验，再按对象 Report 权限读取。 */
final class MdsCnImpactOverview {

    static final int MAX_CONTENTS = 50;
    static final int MAX_REFERENCES = 10;
    static final int MAX_RECORDS = 200;

    private static final String CAPABILITY = MdsCapabilityCatalog.CN_IMPACT_OVERVIEW;

    private static final String SOURCE = MdsQueries.CN_INFO_SOURCE + " + " + MdsQueries.CN_CONTENTS_SOURCE
            + " + /api/{classId}/SvcRelatedObject";

    private MdsCnImpactOverview() {
    }

    static Plan<String, DetailOverview> plan(MdsQueries queries, MdsObjectType.ResolvedObjectRef ref) {
        return new Plan<>(CAPABILITY, List.of(
                new Step<>("cn", Set.of(),
                        context -> internal(
                                queries.fetchChangeNoticeReadModel(ref, context.credential()).stream().toList())),
                new Step<>("contents", Set.of("cn"),
                        context -> context.dependency("cn").total() == 0 ? internal(List.of())
                                : internal(contents(queries, ref, context.credential()))),
                new Step<>("reports", Set.of("cn", "contents"),
                        context -> internal(reports(queries, context.credential(), context.dependency("contents"))))),
                MdsCnImpactOverview::assemble);
    }

    private static AgentQueryResult<?> internal(List<?> rows) {
        return new AgentQueryResult<>(rows.size(), rows, SOURCE, CAPABILITY, "internal");
    }

    private static List<MdsQueries.ChangeNoticeContentRow> contents(MdsQueries queries,
            MdsObjectType.ResolvedObjectRef ref, String token) {
        var body = queries.query(MdsQueries.CN_CONTENTS_SOURCE, token,
                Map.of("ident", ref.queryIdent(), "productionDataFlag", false),
                Map.of("MPERM_OP_ID", ref.type().searchPermOpId()));
        if (!body.isArray() || body.size() > MAX_CONTENTS)
            throw invalid();
        var rows = new ArrayList<MdsQueries.ChangeNoticeContentRow>();
        for (var row : body)
            rows.add(content(row, ref.queryIdent()));
        return List.copyOf(rows);
    }

    private static MdsQueries.ChangeNoticeContentRow content(JsonNode row, String ident) {
        var owner = row.path("changeNoticeId");
        if (!row.isObject() || !owner.isString() || !ident.equals(owner.stringValue()))
            throw invalid();
        return new MdsQueries.ChangeNoticeContentRow(ident, text(row, "className", true),
                text(row, "objIdent", true).strip(), text(row, "description", false), text(row, "objState", false),
                text(row, "objActiveState", false));
    }

    private static List<MdsObjectType.ResolvedObjectRef> references(List<MdsQueries.ChangeNoticeContentRow> rows,
            boolean versioned) {
        var refs = new LinkedHashMap<String, MdsObjectType.ResolvedObjectRef>();
        for (var row : rows) {
            var type = typeByName(row.className());
            requireCompleteRecipeIdentity(type, row.objIdent(), versioned);
            var ref = resolve(type, row.objIdent(), versioned);
            refs.putIfAbsent(type.key() + ":" + ref.queryIdent(), ref);
        }
        if (refs.size() > MAX_REFERENCES)
            throw invalid();
        return List.copyOf(refs.values());
    }

    private static MdsObjectType.ResolvedObjectRef resolve(MdsObjectType type, String ident, boolean versioned) {
        try {
            return type.resolve(ident, versioned);
        }
        catch (MdsObjectType.InvalidIdentException error) {
            throw invalid();
        }
    }

    private static void requireCompleteRecipeIdentity(MdsObjectType type, String ident, boolean versioned) {
        if (type == MdsObjectType.RECIPE) {
            // CN 在关闭版本管控时丢弃 Recipe namespace，不可用 Default 猜测身份。
            if (!versioned || !MdsObjectType.NAMESPACED_VERSIONED_FULL_PATTERN.matcher(ident).matches())
                throw invalid();
        }
    }

    private static MdsObjectType typeByName(String name) {
        return MdsObjectType.RELATED_OBJECT_TYPES.stream()
            .map(MdsObjectType::requireRelatedType)
            .filter(type -> type.mdsClassName().equals(name))
            .findFirst()
            .orElseThrow(MdsCnImpactOverview::invalid);
    }

    private static List<Report> reports(MdsQueries queries, String token, AgentQueryResult<?> contentResult) {
        var contents = contentResult.rows().stream().map(MdsQueries.ChangeNoticeContentRow.class::cast).toList();
        var references = references(contents, queries.recipeVersionControl());
        var reports = new ArrayList<Report>();
        int total = 0;
        for (var ref : references) {
            var entries = MdsCnImpactReport.parse(queries.relatedObject(ref, token), MAX_RECORDS - total);
            total += entries.size();
            reports.add(new Report(ref, entries));
        }
        return List.copyOf(reports);
    }

    private static AgentQueryResult<DetailOverview> assemble(ResultContext context) {
        var parent = context.dependency("cn");
        if (parent.total() == 0)
            return MdsQueries.emptyDetail(SOURCE, CAPABILITY);
        var cn = MdsQueries.onlyRow(parent, MdsQueries.ChangeNoticeReadModel.class);
        var contents = context.dependency("contents")
            .rows()
            .stream()
            .map(MdsQueries.ChangeNoticeContentRow.class::cast)
            .toList();
        var reports = context.dependency("reports").rows().stream().map(Report.class::cast).toList();
        return MdsQueries.singleDetail(project(cn, contents, reports), SOURCE, CAPABILITY);
    }

    private static DetailOverview project(MdsQueries.ChangeNoticeReadModel cn,
            List<MdsQueries.ChangeNoticeContentRow> contents, List<Report> reports) {
        var base = projectChangeNoticeOverview(cn, contents, DEFAULT_SECTION_DISPLAY_LIMIT);
        var fields = new ArrayList<>(base.fields());
        fields.add(new Field("已查询关联对象数", String.valueOf(reports.size())));
        fields.add(new Field("关联记录总数",
                String.valueOf(reports.stream().mapToInt(report -> report.entries().size()).sum())));
        var sections = new ArrayList<>(base.sections());
        sections.add(section(reports, true));
        sections.add(section(reports, false));
        var notices = new ArrayList<>(base.notices());
        notices.add("仅查询 CN 绑定对象的一层关联，不递归展开；没有返回关联不证明绑定对象存在或不存在。");
        return new DetailOverview(cn.ident(), fields, sections, notices);
    }

    private static DetailSection section(List<Report> reports, boolean inUsed) {
        var rows = reports.stream()
            .flatMap(report -> report.entries()
                .stream()
                .filter(entry -> entry.inUsed() == inUsed)
                .map(entry -> projectedRow(report.ref(), entry)))
            .toList();
        return buildSection(inUsed ? "被谁引用（InUsed 影响面）" : "依赖对象（Using 上游依赖）", rows, DEFAULT_SECTION_DISPLAY_LIMIT,
                List.of(new Column("绑定对象类", "sourceClass"), new Column("绑定对象标识", "sourceIdent"),
                        new Column("视图", "scope"), new Column("关联对象类", "targetClass"),
                        new Column("关联对象标识", "targetIdent"), new Column("部署状态", "curSetupState"),
                        new Column("Active", "active"), new Column("Reserve", "reserve"),
                        new Column("Obsolete", "obsolete")),
                item -> item, "未返回该方向的关联记录。");
    }

    private static Map<String, Object> projectedRow(MdsObjectType.ResolvedObjectRef ref,
            MdsCnImpactReport.Entry entry) {
        return row("sourceClass", ref.type().classId(), "sourceIdent", ref.queryIdent(), "scope", entry.scope(),
                "targetClass", entry.targetClass(), "targetIdent", entry.targetIdent(), "curSetupState", entry.state(),
                "active", entry.active(), "reserve", entry.reserve(), "obsolete", entry.obsolete());
    }

    static String text(JsonNode node, String key, boolean required) {
        var value = node.path(key);
        if (value.isMissingNode() || value.isNull()) {
            if (required)
                throw invalid();
            return "";
        }
        if (!value.isString())
            throw invalid();
        String text = value.stringValue();
        if (required && text.isBlank())
            throw invalid();
        return text;
    }

    static IllegalStateException invalid() {
        return new IllegalStateException("MDS returned an invalid or excessive CN impact result");
    }

    private record Report(MdsObjectType.ResolvedObjectRef ref, List<MdsCnImpactReport.Entry> entries) {
    }

}
