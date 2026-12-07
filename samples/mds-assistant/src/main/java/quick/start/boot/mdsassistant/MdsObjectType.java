package quick.start.boot.mdsassistant;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * MDS 对象类型唯一规则来源：按操作分离 Search / Report 权限码，并在应用入站边界一次性完成 版本与命名空间规范化，产出不可变
 * {@link ResolvedObjectRef}。
 */
enum MdsObjectType {

    PRODUCT("product", "PR03", "Product", "Product_Search", "Product_Report", IdentKind.VERSIONED, true),
    PROCESS("process", "PC03", "Process", "Process_Search", "Process_Report", IdentKind.VERSIONED, true),
    ROUTE("route", "PC02", "Route", "Route_Search", "Route_Report", IdentKind.VERSIONED, true),
    STEP("step", "PC01", "Step", "Step_Search", "Step_Report", IdentKind.VERSIONED, true),
    EQUIPMENT("equipment", "EQ01", "Equipment", "Equipment_Search", "Equipment_Report", IdentKind.PLAIN, true),
    LRCP("lrcp", "EQ10", "Logical Recipe", "Logical_Recipe_Search", "Logical_Recipe_Report", IdentKind.LRCP, true),
    RECIPE("recipe", "EQ11", "Machine Recipe", "Machine_Recipe_Search", "Machine_Recipe_Report", IdentKind.RECIPE,
            true),
    EDC_PLAN("edc_plan", "EQ12", "EDC Plan", "EDC_Plan_Search", "EDC_Plan_Report", IdentKind.PLAIN, true),
    EDC_SPEC("edc_spec", "EQ13", "EDC Specifications", "EDC_Specifications_Search", "EDC_Specifications_Report",
            IdentKind.PLAIN, true),
    FAB("fab", "FA01", "Fab", "Fab_Search", null, IdentKind.PLAIN, false),
    AREA("area", "FA02", "Area", "Area_Search", null, IdentKind.PLAIN, false),
    DEPARTMENT("department", "FA03", "Department", "Department_Search", null, IdentKind.PLAIN, false),
    BOM("bom", "PR13", "Bill Of Material", "Bill_of_Material_Search", null, IdentKind.PLAIN, false),
    CARRIER("carrier", "DR06", "Carrier", "Carrier_Search", null, IdentKind.PLAIN, false),
    CARRIER_CATEGORY("carrier_category", "DR07", "Carrier Category", "Carrier_Category_Search", null, IdentKind.PLAIN,
            false),
    CARRIER_USAGE_TYPE("carrier_usage_type", "DR11", "Carrier Usage Type", "Carrier_Usage_Type_Search", null,
            IdentKind.PLAIN, false),
    RETICLE("reticle", "DR04", "Reticle", "Reticle_Search", null, IdentKind.PLAIN, false),
    RETICLE_GROUP("reticle_group", "DR05", "Reticle Group", "Reticle_Group_Search", null, IdentKind.PLAIN, false),
    RETICLE_POD("reticle_pod", "DR08", "Reticle Pod", "Reticle_Pod_Search", null, IdentKind.PLAIN, false),
    RETICLE_POD_TYPE("reticle_pod_type", "DR09", "Reticle Pod Type", "Reticle_Pod_Type_Search", null, IdentKind.PLAIN,
            false),
    REASON_CODE("reason_code", "CS02", "Reason Code", "Reason_Code_Search", null, IdentKind.COMPOUND, false),
    MESSAGE_CODE("message_code", "CS03", "Message Code", "Message_Code_Search", null, IdentKind.COMPOUND, false),
    CDA_CODE("cda_code", "CS13", "Customer Defined Attribute Code", "Customer_Defined_Code_Search", null,
            IdentKind.COMPOUND, false),
    CN("cn", "CN", "Change Notice", "Change_Notice_Search", "Change_Notice_Report", IdentKind.PLAIN, true),
    FORMULA("formula", "EQ14", "Calculation Formula", "Calculation_Formula_Search", "Calculation_Formula_Report",
            IdentKind.PLAIN, false);

    static final String SEGMENT_REGEX = "[A-Za-z0-9_-]{1,128}";

    static final String VERSION_REGEX = "[0-9]{1,12}";

    static final Pattern SEGMENT_PATTERN = Pattern.compile("^" + SEGMENT_REGEX + "$");

    static final Pattern VERSION_PATTERN = Pattern.compile("^" + VERSION_REGEX + "$");

    static final Pattern VERSIONED_FULL_PATTERN = Pattern.compile("^" + SEGMENT_REGEX + "\\." + VERSION_REGEX + "$");

    static final Pattern NAMESPACED_VERSIONED_FULL_PATTERN = Pattern
        .compile("^" + SEGMENT_REGEX + "\\." + SEGMENT_REGEX + "\\." + VERSION_REGEX + "$");

    static final String DEFAULT_RECIPE_NAMESPACE = "Default";

    static final List<String> RELATED_OBJECT_TYPES = Arrays.stream(values())
        .filter(type -> type.relatedAllowlisted)
        .map(MdsObjectType::key)
        .toList();

    static final String RELATED_TYPE_REGEX = "^(" + String.join("|", RELATED_OBJECT_TYPES) + ")$";

    private static final Map<String, MdsObjectType> RELATED_BY_KEY = Arrays.stream(values())
        .filter(type -> type.relatedAllowlisted)
        .collect(Collectors.toUnmodifiableMap(MdsObjectType::key, Function.identity()));

    private final String key;

    private final String classId;

    private final String mdsClassName;

    private final String searchPermOpId;

    private final String reportPermOpId;

    private final IdentKind identKind;

    private final boolean relatedAllowlisted;

    MdsObjectType(String key, String classId, String mdsClassName, String searchPermOpId, String reportPermOpId,
            IdentKind identKind, boolean relatedAllowlisted) {
        this.key = key;
        this.classId = classId;
        this.mdsClassName = mdsClassName;
        this.searchPermOpId = searchPermOpId;
        this.reportPermOpId = reportPermOpId;
        this.identKind = identKind;
        this.relatedAllowlisted = relatedAllowlisted;
    }

    String key() {
        return key;
    }

    String classId() {
        return classId;
    }

    String mdsClassName() {
        return mdsClassName;
    }

    String searchPermOpId() {
        return searchPermOpId;
    }

    String reportPermOpId() {
        return reportPermOpId;
    }

    static MdsObjectType requireRelatedType(String key) {
        MdsObjectType type = key == null ? null : RELATED_BY_KEY.get(key.strip());
        if (type == null) {
            throw new InvalidIdentException("不支持的对象类型，仅支持 " + String.join("/", RELATED_OBJECT_TYPES));
        }
        return type;
    }

    ResolvedObjectRef resolve(String rawIdent, boolean recipeVersionControl) {
        String normalized = rawIdent == null ? "" : rawIdent.strip();
        if (normalized.isEmpty()) {
            throw new InvalidIdentException("请提供准确的" + mdsClassName + "标识");
        }
        return switch (identKind) {
            case PLAIN -> resolvePlain(normalized);
            case COMPOUND -> resolveCompound(normalized);
            case VERSIONED -> resolveVersioned(normalized);
            case LRCP -> resolveLrcp(normalized, recipeVersionControl);
            case RECIPE -> resolveRecipe(normalized, recipeVersionControl);
        };
    }

    private ResolvedObjectRef resolvePlain(String raw) {
        if (!SEGMENT_PATTERN.matcher(raw).matches()) {
            throw new InvalidIdentException("请提供不含版本号的" + mdsClassName + "标识");
        }
        return new ResolvedObjectRef(this, raw, raw, raw);
    }

    private ResolvedObjectRef resolveCompound(String raw) {
        if (!Pattern.matches(IdentSyntax.COMPOUND.format(), raw)) {
            throw new InvalidIdentException("请提供两个字段以句点连接的完整" + mdsClassName + "标识；两段均不能为空（不是版本号）");
        }
        return new ResolvedObjectRef(this, raw, raw, raw);
    }

    private ResolvedObjectRef resolveVersioned(String raw) {
        if (!VERSIONED_FULL_PATTERN.matcher(raw).matches()) {
            throw new InvalidIdentException("请提供含版本号的完整" + mdsClassName + "标识（如 ID.0）");
        }
        return new ResolvedObjectRef(this, raw, raw, raw);
    }

    private ResolvedObjectRef resolveLrcp(String raw, boolean recipeVersionControl) {
        int dot = raw.indexOf('.');
        if (dot < 0) {
            if (!SEGMENT_PATTERN.matcher(raw).matches()) {
                throw new InvalidIdentException("请提供准确的 Logical Recipe 标识");
            }
            String queryIdent = raw + ".0";
            String objectInfoExpected = recipeVersionControl ? queryIdent : raw;
            return new ResolvedObjectRef(this, raw, queryIdent, objectInfoExpected);
        }
        if (!VERSIONED_FULL_PATTERN.matcher(raw).matches()) {
            throw new InvalidIdentException("请提供准确的 Logical Recipe 标识（如 LRCP_A 或 LRCP_A.0）");
        }
        String base = raw.substring(0, dot);
        String version = raw.substring(dot + 1);
        if (!recipeVersionControl) {
            if (!"0".equals(version)) {
                throw new InvalidIdentException("当前环境未开启 Recipe 版本管控，仅支持无版本或 .0 标识，请核对 LRCP 标识");
            }
            return new ResolvedObjectRef(this, raw, raw, base);
        }
        return new ResolvedObjectRef(this, raw, raw, raw);
    }

    private ResolvedObjectRef resolveRecipe(String raw, boolean recipeVersionControl) {
        String[] parts = raw.split("\\.", -1);
        return switch (parts.length) {
            case 1 -> resolveBareRecipe(raw, recipeVersionControl);
            case 2 -> resolveNamespacedRecipe(raw, parts, recipeVersionControl);
            case 3 -> resolveVersionedRecipe(raw, parts, recipeVersionControl);
            default -> throw new InvalidIdentException("Machine Recipe 标识最多包含命名空间、名称和版本三段（如 Default.RCP_A.0）");
        };
    }

    private ResolvedObjectRef resolveBareRecipe(String raw, boolean recipeVersionControl) {
        if (!SEGMENT_PATTERN.matcher(raw).matches()) {
            throw new InvalidIdentException("请提供准确的 Machine Recipe 标识");
        }
        String queryIdent = DEFAULT_RECIPE_NAMESPACE + "." + raw + ".0";
        return new ResolvedObjectRef(this, raw, queryIdent, recipeVersionControl ? queryIdent : raw);
    }

    private ResolvedObjectRef resolveNamespacedRecipe(String raw, String[] parts, boolean recipeVersionControl) {
        if (!SEGMENT_PATTERN.matcher(parts[0]).matches() || !SEGMENT_PATTERN.matcher(parts[1]).matches()) {
            throw new InvalidIdentException("请提供准确的 Machine Recipe 标识（如 Default.RCP_A 或 Default.RCP_A.0）");
        }
        if (VERSION_PATTERN.matcher(parts[1]).matches()) {
            throw new InvalidIdentException("Machine Recipe 带版本号时必须包含命名空间，例如 Default." + raw);
        }
        String queryIdent = parts[0] + "." + parts[1] + ".0";
        return new ResolvedObjectRef(this, raw, queryIdent, recipeVersionControl ? queryIdent : parts[1]);
    }

    private ResolvedObjectRef resolveVersionedRecipe(String raw, String[] parts, boolean recipeVersionControl) {
        if (!SEGMENT_PATTERN.matcher(parts[0]).matches() || !SEGMENT_PATTERN.matcher(parts[1]).matches()
                || !VERSION_PATTERN.matcher(parts[2]).matches()) {
            throw new InvalidIdentException("请提供准确的 Machine Recipe 三段标识（如 Default.RCP_A.0）");
        }
        if (!recipeVersionControl && !"0".equals(parts[2])) {
            throw new InvalidIdentException("当前环境未开启 Recipe 版本管控，仅支持无版本或 .0 标识，请核对 Machine Recipe 标识");
        }
        String objectInfoExpected = recipeVersionControl ? raw : parts[1];
        return new ResolvedObjectRef(this, raw, raw, objectInfoExpected);
    }

    IdentSyntax identSyntax() {
        return identKind.syntax;
    }

    record IdentSyntax(String format, int maxLength) {
        static final IdentSyntax PLAIN = new IdentSyntax(SEGMENT_REGEX, 128);
        static final IdentSyntax COMPOUND = new IdentSyntax(SEGMENT_REGEX + "\\." + SEGMENT_REGEX, 257);
        static final IdentSyntax VERSIONED = new IdentSyntax(SEGMENT_REGEX + "\\." + VERSION_REGEX, 141);
        static final IdentSyntax LRCP = new IdentSyntax(SEGMENT_REGEX + "(\\." + VERSION_REGEX + ")?", 141);
        static final IdentSyntax FLEXIBLE = new IdentSyntax(SEGMENT_REGEX + "(\\." + SEGMENT_REGEX + "){0,2}", 386);

    }

    private enum IdentKind {

        PLAIN(IdentSyntax.PLAIN), COMPOUND(IdentSyntax.COMPOUND), VERSIONED(IdentSyntax.VERSIONED),
        LRCP(IdentSyntax.LRCP), RECIPE(IdentSyntax.FLEXIBLE);

        private final IdentSyntax syntax;

        IdentKind(IdentSyntax syntax) {
            this.syntax = syntax;
        }

    }

    /**
     * 纯对象身份与规范化标识：不含操作专属权限，供具体操作适配（getObjectInfo / relatedObject）各自绑定权限与响应契约。
     */
    record ResolvedObjectRef(MdsObjectType type, String rawIdent, String queryIdent, String objectInfoResponseIdent) {

        ResolvedObjectRef {
            Objects.requireNonNull(type, "type");
            if (rawIdent == null || rawIdent.isBlank()) {
                throw new IllegalArgumentException("rawIdent must not be blank");
            }
            if (queryIdent == null || queryIdent.isBlank()) {
                throw new IllegalArgumentException("queryIdent must not be blank");
            }
            if (objectInfoResponseIdent == null || objectInfoResponseIdent.isBlank()) {
                throw new IllegalArgumentException("objectInfoResponseIdent must not be blank");
            }
        }

    }

    static final class InvalidIdentException extends RuntimeException {

        InvalidIdentException(String message) {
            super(message);
        }

    }

}
