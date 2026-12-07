package quick.start.boot.mdsassistant;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import quick.start.boot.agentplatform.core.AgentQueryResult;
import tools.jackson.databind.JsonNode;

import static quick.start.boot.mdsassistant.MdsDetailProjections.*;

/** 已核实的单对象主数据契约；注册与严格公开投影使用同一份字段白名单。 */
final class MdsMasterData {

    private static final List<Definition> DEFINITIONS = List.of(
            definition(MdsObjectType.FAB, "fabId", "工厂", field("prefixVal", "前导字符")),
            definition(MdsObjectType.AREA, "areaId", "区域", field("fabIdent", "所属工厂"), field("areaKindIdent", "区域类别"),
                    field("departmentIdent", "所属部门"), field("sectionIdent", "所属科室")),
            definition(MdsObjectType.DEPARTMENT, "departmentId", "部门"), definition(MdsObjectType.BOM, "bomId", "BOM"),
            definition(MdsObjectType.CARRIER, "carrierId", "载具", field("carrierCategoryIdent", "载具类别"),
                    field("fabId", "所属工厂"), field("contents", "容纳内容"), field("usageTypeIdent", "用途类型")),
            definition(MdsObjectType.CARRIER_CATEGORY, "carrierCategoryId", "载具类别"),
            definition(MdsObjectType.CARRIER_USAGE_TYPE, "carrierUsageTypeId", "载具用途类型"),
            definition(
                    MdsObjectType.RETICLE, "reticleId", "光罩", field("fabId", "所属工厂"), field("reticleGroupIdent", "光罩组"),
                    field("partNumber", "部件编号"), field("serialNumber", "序列号"), field("status", "光罩状态")),
            definition(MdsObjectType.RETICLE_GROUP, "reticleGroupId", "光罩组"), definition(MdsObjectType.RETICLE_POD,
                    "reticlePodId", "光罩盒", field("reticlePodTypeIdent", "光罩盒类型"), field("fabId", "所属工厂")),
            definition(MdsObjectType.RETICLE_POD_TYPE, "reticlePodTypeId", "光罩盒类型"),
            definition(MdsObjectType.REASON_CODE,
                    new Identity(List.of(field("reasonCategoryId", "原因类别"), field("reasonCodeId", "原因代码"))), "原因代码",
                    field("releaseCode", "解除代码"), field("abnormalMark", "异常标记"), field("notificationIdent", "通知标识")),
            definition(MdsObjectType.MESSAGE_CODE,
                    new Identity(List.of(field("service", "所属服务"), field("messageCode", "消息代码"))), "消息代码",
                    field("notificationIdent", "通知标识")),
            definition(MdsObjectType.CDA_CODE,
                    new Identity(
                            List.of(field("customerDefTypeIdent", "自定义属性类型"), field("customerDefCode", "自定义属性代码"))),
                    "自定义属性代码"));

    private MdsMasterData() {
    }

    static List<MdsQueryContract> contracts(MdsQueries queries) {
        return DEFINITIONS.stream().map(definition -> definition.contract(queries)).toList();
    }

    private static Definition definition(MdsObjectType type, String identityKey, String title, PublicField... extra) {
        return definition(type, new Identity(List.of(field(identityKey, title + " ID"))), title, extra);
    }

    private static Definition definition(MdsObjectType type, Identity identity, String title, PublicField... extra) {
        var fields = new java.util.ArrayList<PublicField>(identity.publicFields());
        fields.addAll(Arrays.asList(extra));
        fields.add(field("description", "描述"));
        fields.add(field("curSetupState", "主数据部署状态"));
        return new Definition(type, identity, title, List.copyOf(fields));
    }

    private static PublicField field(String key, String label) {
        return new PublicField(key, label);
    }

    private static void requireIdentity(JsonNode body, String key, String expected) {
        var value = body.path(key);
        if (!value.isString() || !expected.equals(value.stringValue()))
            throw invalid();
    }

    private static String text(JsonNode body, String key) {
        var value = body.path(key);
        if (value.isMissingNode() || value.isNull())
            return "";
        if (!value.isString())
            throw invalid();
        return value.stringValue();
    }

    private static IllegalStateException invalid() {
        return new IllegalStateException("MDS returned an invalid master data result");
    }

    private record Definition(MdsObjectType type, Identity identity, String title, List<PublicField> fields) {
        String capabilityId() {
            return type.key() + ".detail";
        }

        String description() {
            return "按明确 ID 查询单个" + title + "（" + type.mdsClassName() + "）主数据，仅返回" + title + " ID、"
                    + fields.stream().map(PublicField::label).collect(Collectors.joining("、")) + "；不展开关联对象、人员或权限";
        }

        MdsQueryContract contract(MdsQueries queries) {
            return MdsQueryContract.targeted(capabilityId(), description(), MdsQueryContract.Shape.OBJECT_DETAIL,
                    MdsQueryContract.object(type, identity.inputDescription(title)), List.of("查询" + title + "主数据"),
                    (token, ident) -> read(queries, token, ident), (data, ident) -> title + " "
                            + MdsQueryContract.detailIdent(data, ident) + " 匹配 " + data.total() + " 条主数据记录。");
        }

        AgentQueryResult<DetailOverview> read(MdsQueries queries, String token, String ident) {
            var ref = type.resolve(ident, queries.recipeVersionControl());
            var source = MdsQueries.objectInfoEndpoint(type);
            return queries.getObjectInfo(ref, token)
                .map(body -> project(body, ref.queryIdent()))
                .map(detail -> MdsQueries.singleDetail(detail, source, capabilityId()))
                .orElseGet(() -> MdsQueries.emptyDetail(source, capabilityId()));
        }

        private DetailOverview project(JsonNode body, String ident) {
            requireIdentity(body, "ident", ident);
            identity.validate(body, ident);
            var projected = new java.util.ArrayList<Field>();
            projected.add(new Field(title + " ID", ident));
            fields.forEach(field -> projected.add(new Field(field.label(), text(body, field.key()))));
            return new DetailOverview(ident, List.copyOf(projected), List.of(), List.of());
        }
    }

    /** 标识组成字段同时决定入参说明、响应归属及复合标识的公开字段。 */
    private record Identity(List<PublicField> components) {
        List<PublicField> publicFields() {
            return components.size() == 1 ? List.of() : components;
        }

        String inputDescription(String title) {
            if (components.size() == 1)
                return title + " ID（不含版本，必须原样取自用户问题）";
            return title + "完整复合标识（格式：" + components.stream().map(PublicField::label).collect(Collectors.joining("."))
                    + "；不是版本号，必须原样取自用户问题）";
        }

        void validate(JsonNode body, String ident) {
            var parts = ident.split("\\.", -1);
            for (int i = 0; i < components.size(); i++)
                requireIdentity(body, components.get(i).key(), parts[i]);
        }
    }

    private record PublicField(String key, String label) {
    }

}
