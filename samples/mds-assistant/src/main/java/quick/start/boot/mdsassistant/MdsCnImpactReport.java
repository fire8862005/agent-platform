package quick.start.boot.mdsassistant;

import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;
import static quick.start.boot.mdsassistant.MdsCnImpactOverview.invalid;
import static quick.start.boot.mdsassistant.MdsCnImpactOverview.text;

/** 关联报告入站解析；只接受根、类分组、记录三层，按实际记录计数。 */
final class MdsCnImpactReport {

    private MdsCnImpactReport() {
    }

    static List<Entry> parse(JsonNode body, int remaining) {
        text(body, "ident", true);
        var entries = new ArrayList<Entry>();
        for (var direction : Direction.values()) {
            append(entries, children(body.path(direction.key)), direction, remaining);
        }
        return List.copyOf(entries);
    }

    private static JsonNode children(JsonNode node) {
        if (!node.isObject())
            throw invalid();
        var children = node.path("relatedReportChildrenList");
        if (!children.isArray() || children.size() > MdsCnImpactOverview.MAX_RECORDS)
            throw invalid();
        return children;
    }

    private static void append(List<Entry> entries, JsonNode groups, Direction direction, int remaining) {
        for (var group : groups) {
            String classId = text(group, "classId", true);
            requireClass(classId);
            for (var leaf : children(group)) {
                if (entries.size() >= remaining)
                    throw invalid();
                entries.add(entry(leaf, classId, direction));
            }
        }
    }

    private static void requireClass(String classId) {
        boolean allowed = MdsObjectType.RELATED_OBJECT_TYPES.stream()
            .map(MdsObjectType::requireRelatedType)
            .anyMatch(type -> type.classId().equals(classId));
        if (!allowed)
            throw invalid();
    }

    private static Entry entry(JsonNode node, String classId, Direction direction) {
        if (!node.isObject())
            throw invalid();
        String ownClass = text(node, "classId", false);
        if (!ownClass.isEmpty() && !ownClass.equals(classId))
            throw invalid();
        var nested = node.path("relatedReportChildrenList");
        if (!nested.isMissingNode() && !nested.isNull() && (!nested.isArray() || !nested.isEmpty()))
            throw invalid();
        return new Entry(direction.inUsed, direction.scope, classId, text(node, "label", true),
                text(node, "curSetupState", false), flag(node, "active"), flag(node, "reserve"),
                flag(node, "obsolete"));
    }

    private static Boolean flag(JsonNode node, String key) {
        var value = node.path(key);
        if (value.isMissingNode() || value.isNull())
            return null;
        if (!value.isBoolean())
            throw invalid();
        return value.booleanValue();
    }

    record Entry(boolean inUsed, String scope, String targetClass, String targetIdent, String state, Boolean active,
            Boolean reserve, Boolean obsolete) {
    }

    private enum Direction {

        USING("usingRelatedReport", "当前视图", false), USING_PROD("usingProductionRelatedReport", "生产视图", false),
        IN_USED("inUsedRelatedReport", "当前视图", true), IN_USED_PROD("inUsedProductionRelatedReport", "生产视图", true);

        private final String key;

        private final String scope;

        private final boolean inUsed;

        Direction(String key, String scope, boolean inUsed) {
            this.key = key;
            this.scope = scope;
            this.inUsed = inUsed;
        }

    }

}
