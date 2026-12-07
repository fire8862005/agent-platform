package quick.start.boot.mdsassistant;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import quick.start.boot.agentplatform.core.AgentQueryResult;
import tools.jackson.databind.JsonNode;

/** 只读取指定 Route 第一页操作历史，并投影必要的审计字段。 */
final class MdsRouteHistory {

    static final int PAGE_SIZE = 20;

    private static final String CAPABILITY = MdsCapabilityCatalog.ROUTE_HISTORY;

    private MdsRouteHistory() {
    }

    static AgentQueryResult<MdsDetailProjections.DetailOverview> read(MdsQueries queries, String token,
            MdsObjectType.ResolvedObjectRef ref) {
        var page = page(queries.fetchRouteHistoryPage(token, ref), ref.queryIdent());
        var rows = page.entries().stream().map(MdsRouteHistory::project).toList();
        var section = new MdsDetailProjections.DetailSection("Route 操作历史（最近一页）", page.total(),
                List.of(new MdsDetailProjections.Column("操作时间", "operateTime"),
                        new MdsDetailProjections.Column("事务", "transaction"),
                        new MdsDetailProjections.Column("变更前状态", "preStatus"),
                        new MdsDetailProjections.Column("当前状态", "currentStatus"),
                        new MdsDetailProjections.Column("是否有差异", "hasDiff")),
                rows, "暂无历史记录。",
                page.total() > rows.size() ? "只返回第一页 " + rows.size() + " 条；总数 " + page.total() + " 条，未自动翻页。" : "");
        var notices = page.total() == 0 ? List.of("历史为空不证明 Route 对象不存在；当前接口只返回对象操作历史。") : List.<String>of();
        var overview = new MdsDetailProjections.DetailOverview(ref.queryIdent(),
                MdsDetailProjections.STATUS_REPORT_RETURNED,
                List.of(new MdsDetailProjections.Field("历史记录总数", String.valueOf(page.total())),
                        new MdsDetailProjections.Field("本次返回数", String.valueOf(rows.size()))),
                List.of(section), notices);
        return new AgentQueryResult<>(1, List.of(overview), MdsQueries.ROUTE_HISTORY_SOURCE, CAPABILITY, "detail");
    }

    private static HistoryPage page(JsonNode body, String expectedIdent) {
        if (!body.isObject())
            throw invalid();
        int pageNumber = integer(body, "pageNumber");
        int pageSize = integer(body, "pageSize");
        int total = integer(body, "totalElements");
        int totalPages = integer(body, "totalPages");
        var content = body.path("content");
        validatePageHeader(pageNumber, pageSize, total, totalPages);
        validateContent(content, total);
        var entries = new ArrayList<HistoryEntry>(content.size());
        for (var node : content)
            entries.add(entry(node, expectedIdent));
        return new HistoryPage(total, List.copyOf(entries));
    }

    private static void validatePageHeader(int pageNumber, int pageSize, int total, int totalPages) {
        int expectedPages = total == 0 ? 0 : (int) (((long) total + PAGE_SIZE - 1) / PAGE_SIZE);
        if (pageNumber != 1 || pageSize != PAGE_SIZE || totalPages != expectedPages)
            throw invalid();
    }

    private static void validateContent(JsonNode content, int total) {
        if (!content.isArray() || content.size() > PAGE_SIZE || content.size() > total)
            throw invalid();
    }

    private static int integer(JsonNode body, String field) {
        var value = body.path(field);
        if (!value.isIntegralNumber() || !value.canConvertToInt() || value.intValue() < 0)
            throw invalid();
        return value.intValue();
    }

    private static HistoryEntry entry(JsonNode row, String expectedIdent) {
        if (!row.isObject() || !"PC02".equals(text(row, "classId", true)))
            throw invalid();
        String ident = text(row, "refIdent", true);
        if (!expectedIdent.equals(ident))
            throw invalid();
        String time = text(row, "operateTime", true);
        try {
            LocalDateTime.parse(time.replace(' ', 'T'), DateTimeFormatter.ISO_LOCAL_DATE_TIME);
        }
        catch (DateTimeParseException error) {
            throw invalid();
        }
        return new HistoryEntry(time.replace(' ', 'T'), text(row, "transactionId", false),
                text(row, "preStatus", false), text(row, "currentStatus", false), optionalBoolean(row, "hasDiff"));
    }

    private static String text(JsonNode row, String name, boolean required) {
        var value = row.path(name);
        if (value.isMissingNode() || value.isNull()) {
            if (required)
                throw invalid();
            return "";
        }
        if (!value.isString() || (required && value.stringValue().isBlank()))
            throw invalid();
        return value.stringValue();
    }

    private static String optionalBoolean(JsonNode row, String name) {
        var value = row.path(name);
        if (value.isMissingNode() || value.isNull())
            return "未返回";
        if (!value.isBoolean())
            throw invalid();
        return value.booleanValue() ? "是" : "否";
    }

    private static java.util.Map<String, Object> project(HistoryEntry entry) {
        return MdsDetailProjections.row("operateTime", entry.time(), "transaction", entry.transaction(), "preStatus",
                entry.preStatus(), "currentStatus", entry.currentStatus(), "hasDiff", entry.hasDiff());
    }

    private static IllegalStateException invalid() {
        return new IllegalStateException("MDS returned an invalid Route history page");
    }

    private record HistoryPage(int total, List<HistoryEntry> entries) {
    }

    private record HistoryEntry(String time, String transaction, String preStatus, String currentStatus,
            String hasDiff) {
    }

}
