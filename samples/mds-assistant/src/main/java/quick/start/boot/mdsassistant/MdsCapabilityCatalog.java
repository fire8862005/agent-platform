package quick.start.boot.mdsassistant;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import quick.start.boot.agentplatform.core.AgentQueryResult;
import quick.start.boot.agentplatform.core.BusinessQueryCatalog;
import quick.start.boot.agentplatform.core.BusinessQueryCatalog.Capability;
import quick.start.boot.agentplatform.core.BusinessQueryCatalog.CapabilityDescription;
import quick.start.boot.agentplatform.core.BusinessQueryCatalog.Parameter;
import quick.start.boot.agentplatform.core.BusinessQueryCatalog.ParameterSchema;
import quick.start.boot.agentplatform.core.PlannerBusinessQueryExecutor;
import quick.start.boot.agentplatform.core.ScopedBusinessQueryExecutor;

/**
 * MDS 能力单一定义来源：启动装配期同时构建框架 {@link BusinessQueryCatalog} 与不含 handler 的只读业务元数据视图。
 */
final class MdsCapabilityCatalog {

    static final String LATEST_FLOW = "flow.latest";

    static final String FLOW_DETAIL = "flow.detail";

    static final String FLOW_VERSIONS = "flow.versions";

    static final String FLOW_DEPLOYMENT = "flow.deployment";

    static final String FLOW_STEP_OVERVIEW = "flow.step.overview";

    static final String EQUIPMENT_MASTER = "equipment.master";

    static final String EQUIPMENT_LIST = "equipment.list";

    static final String STEP_MASTER = "step.master";

    static final String CPO_FLOW_DETAIL = "cpo.flow.detail";

    static final String CPO_OPERATION_OVERVIEW = "cpo.operation.overview";

    static final String CN_OVERVIEW = "cn.overview";

    static final String OBJECT_RELATED = "object.related";

    static final String PRODUCT_MASTER = "product.master";

    static final String PRODUCT_PROCESS_OVERVIEW = "product.process.overview";

    static final String LRCP_DETAIL = "lrcp.detail";

    static final String LRCP_EQUIPMENT_OVERVIEW = "lrcp.equipment.overview";

    static final String EQUIPMENT_RECIPE_OVERVIEW = "equipment.recipe.overview";

    static final String EDC_PLAN_DETAIL = "edc.plan.detail";

    static final String EDC_SPEC_DETAIL = "edc.spec.detail";

    static final String EDC_FORMULA_DETAIL = "edc.formula.detail";

    static final String EDC_PLAN_FORMULA_OVERVIEW = "edc.plan.formula.overview";

    static final String KIND_SINGLE = "单项查询";

    static final String KIND_COMPOSITE = "跨接口组合";

    static final String KIND_CROSS_CUTTING = "横向通用";

    /** Stage 0 垂直切片获准暴露子集：1 项原子查询 + 1 项固定跨接口组合。 */
    static final Set<String> STAGE_0_MCP_CAPABILITY_IDS = Set.of(EQUIPMENT_MASTER, FLOW_STEP_OVERVIEW);

    private static final String IDENT = MdsObjectType.SEGMENT_REGEX;

    private static final String VERSIONED_IDENT = IDENT + "\\." + MdsObjectType.VERSION_REGEX;

    private static final String LRCP_IDENT = IDENT + "(\\." + MdsObjectType.VERSION_REGEX + ")?";

    private static final String RELATED_IDENT = IDENT + "(\\." + IDENT + "){0,2}";

    private static final Map<String, String> DEPLOYMENT_STATES = Map.of("", "未返回状态", "Deployed", "已部署", "WaitForDeploy",
            "待部署", "Deploying", "部署中", "FailToDeploy", "部署失败");

    private MdsCapabilityCatalog() {
    }

    static Assembly assemble(MdsQueries queries) {
        var entries = new ArrayList<Registration>();
        entries.add(new Registration(
                Capability.singleParameter(LATEST_FLOW, "查询或统计最新版流程，可限定流程 ID",
                        parameter("流程 ID，可省略", false, IDENT, 128), List.of("查询最新版流程", "统计当前最新版流程数量"), queries::flows),
                KIND_SINGLE, (data, ident) -> "找到 " + data.total() + " 条最新版流程。"));
        entries.add(new Registration(
                versionedCapability(FLOW_DETAIL, "仅查询指定流程版本的基础概览与操作编号清单（不含步骤名称、能力、类型或部署状态）",
                        "完整流程标识（格式：ID.版本号，必须原样取自用户问题）", List.of("查询流程详情", "查询流程基础概览", "查询流程操作数量"), queries::flowDetail),
                KIND_SINGLE, (data, ident) -> summarizeDetailWithSection(data, "流程", "个操作")));
        entries.add(new Registration(
                versionedCapability(FLOW_STEP_OVERVIEW, "组合查询流程的操作和步骤总览（含每个步骤的名称、能力、类型和部署状态）",
                        "完整流程标识（格式：ID.版本号，必须原样取自用户问题）", List.of("查询流程有哪些步骤", "查询流程的操作和步骤总览", "查询每个步骤的名称、能力、类型或部署状态"),
                        queries::flowStepOverview),
                KIND_COMPOSITE, (data, ident) -> "流程 " + detailIdent(data, ident) + " 的步骤和步骤主数据见下方。"));
        entries.add(new Registration(
                Capability.singleParameter(FLOW_VERSIONS, "列出同一流程的历史和当前版本及部署状态",
                        parameter("流程 ID（不含版本，必须原样取自用户问题）", true, IDENT, 128), List.of("查询某流程有哪些版本", "查询流程历史版本"),
                        queries::flowVersions),
                KIND_SINGLE, (data, ident) -> "流程 " + ident + " 有 " + data.total() + " 个可见版本。"));
        entries.add(new Registration(
                versionedCapability(FLOW_DEPLOYMENT, "查询指定流程版本是否已部署、当前部署状态", "完整流程标识（格式：ID.版本号，必须原样取自用户问题）",
                        List.of("查询指定版本是否已经部署", "查询流程部署状态"), queries::flowDeployment),
                KIND_SINGLE, MdsCapabilityCatalog::summarizeDeployment));
        entries.add(new Registration(
                Capability.singleParameter(EQUIPMENT_MASTER, "按设备 ID 查询单台设备主数据、所属工厂和设备种类",
                        parameter("设备 ID（不含版本，必须原样取自用户问题）", true, IDENT, 128), List.of("查询设备所属工厂", "查询设备类别", "查询设备主数据"),
                        queries::equipment),
                KIND_SINGLE, (data, ident) -> "找到设备 " + detailIdent(data, ident) + " 的主数据，资料见下方。"));
        entries.add(new Registration(
                new Capability<>(EQUIPMENT_LIST, "列出或查询当前账号可见的设备主数据列表（业务数据查询，非能力发现）", List.of(),
                        List.of("查询设备列表", "列出我有权限查看的设备", "查看可见设备清单"), (token, args) -> queries.equipmentList(token)),
                KIND_SINGLE, (data, ident) -> "找到 " + data.total() + " 条可见设备记录。"));
        entries.add(new Registration(
                versionedCapability(STEP_MASTER, "查询单个步骤主数据的步骤名称、能力、类型和部署状态", "完整步骤标识（格式：ID.版本号，必须原样取自用户问题）",
                        List.of("查询步骤名称", "查询步骤主数据", "查询步骤能力、类型或部署状态"), queries::stepMaster),
                KIND_SINGLE, (data, ident) -> "找到步骤 " + detailIdent(data, ident) + " 的主数据，资料见下方。"));
        entries.add(new Registration(
                versionedCapability(CPO_FLOW_DETAIL, "查询指定 CPO 流程及其对应操作、route、step、recipe、EDC 和对应操作配置",
                        "完整 CPO 流程标识（格式：ID.版本号）", List.of("查询 CPO 流程详情", "查询对应工艺流程操作配置", "查看流程的 route 和 EDC 配置"),
                        queries::cpoFlowDetail),
                KIND_SINGLE, (data, ident) -> summarizeDetailWithSection(data, "CPO 流程", "个对应操作")));
        entries.add(new Registration(
                versionedCapability(CPO_OPERATION_OVERVIEW, "组合查询 CPO 操作配置和对应步骤主数据，按 MDS 返回的 stepIdent 关联",
                        "完整 CPO 流程标识（格式：ID.版本号）", List.of("查询 CPO 每个操作对应的步骤、route 和配置", "查看对应操作的步骤能力及部署状态"),
                        queries::cpoOperationOverview),
                KIND_COMPOSITE, (data, ident) -> "CPO 流程 " + detailIdent(data, ident) + " 的操作配置与步骤主数据见下方。"));
        entries.add(new Registration(
                Capability.singleParameter(CN_OVERVIEW, "查询指定变更单（Change Notice）状态及其绑定的建模对象清单",
                        parameter("变更单编号（不含版本，必须原样取自用户问题）", true, IDENT, 128),
                        List.of("查询变更单内容", "查看 CN 单绑定了哪些对象和部署状态"), queries::changeNoticeOverview),
                KIND_COMPOSITE, (data, ident) -> summarizeDetailWithSection(data, "变更单", "个绑定对象")));
        entries.add(new Registration(new Capability<>(OBJECT_RELATED, "查询指定建模对象的上游依赖（Using）与被谁引用（InUsed）影响面", List
            .of(new Parameter("objectType",
                    "对象类型，严格按术语映射：product(产品)/process(流程)/route(路径)/step(步骤)/equipment(设备，不含配方)/lrcp(逻辑配方)/recipe(机台配方或Machine Recipe)/edc_plan(EDC计划)/edc_spec(EDC规格)/cn(变更单)",
                    true, Pattern.compile(MdsObjectType.RELATED_TYPE_REGEX),
                    ParameterSchema.stringEnum(MdsObjectType.RELATED_OBJECT_TYPES)),
                    parameter("对象标识（保持用户原话，不擅自补版本或命名空间）", true, RELATED_IDENT, 386)),
                List.of("查询某个步骤、设备、流程、产品、逻辑配方、机台配方、EDC 或变更单被谁引用或使用", "分析建模对象的关联影响面与上游依赖"),
                (token, args) -> queries.objectRelated(token, args.get("objectType"), args.get("ident"))),
                KIND_CROSS_CUTTING, MdsCapabilityCatalog::summarizeRelated));
        entries.add(new Registration(
                versionedCapability(PRODUCT_MASTER, "按产品完整标识查询产品主数据、产品组、制造层、默认流程与部署状态", "完整产品标识（格式：ID.版本号，必须原样取自用户问题）",
                        List.of("查询产品主数据", "查询某产品绑定的默认流程和光罩集"), queries::productMaster),
                KIND_SINGLE, (data, ident) -> "找到产品 " + detailIdent(data, ident) + " 的主数据，资料见下方。"));
        entries.add(new Registration(
                versionedCapability(PRODUCT_PROCESS_OVERVIEW, "组合查询产品主数据、默认工艺流程及对应步骤主数据",
                        "完整产品标识（格式：ID.版本号，必须原样取自用户问题）", List.of("查询某产品对应的默认流程及所有步骤状态", "查看产品绑定的流程步骤总览"),
                        queries::productProcessOverview),
                KIND_COMPOSITE, (data, ident) -> "产品 " + detailIdent(data, ident) + " 的默认流程与步骤总览见下方。"));
        entries.add(new Registration(
                Capability.singleParameter(LRCP_DETAIL, "查询逻辑配方（Logical Recipe）详情、默认配方设置与特殊机台设置（含关联 EDC）",
                        parameter("LRCP 标识（保持用户原话，不擅自补 .0）", true, LRCP_IDENT, 141),
                        List.of("查询逻辑配方详情", "查看 LRCP 默认设置和特殊机台设置及关联 EDC"), queries::lrcpDetail),
                KIND_SINGLE, (data, ident) -> "找到逻辑配方 " + detailIdent(data, ident) + " 的详情与配方设置，见下方。"));
        entries.add(new Registration(Capability.singleParameter(LRCP_EQUIPMENT_OVERVIEW, "按逻辑配方（LRCP）查询机台配方映射及部署状态",
                parameter("LRCP 标识（保持用户原话，不擅自补 .0）", true, LRCP_IDENT, 141),
                List.of("查询某逻辑配方在各机台的配方映射与部署状态", "查 LRCP 关联的机台与 Machine Recipe"), queries::lrcpEquipmentOverview),
                KIND_COMPOSITE, (data, ident) -> summarizeDetailWithSection(data, "逻辑配方", "条机台配方映射")));
        entries.add(new Registration(
                Capability.singleParameter(EQUIPMENT_RECIPE_OVERVIEW,
                        "按设备 ID 反查该设备/机台绑定的逻辑配方（LRCP）、机台配方（Machine Recipe）映射及部署状态",
                        parameter("设备 ID（不含版本，必须原样取自用户问题）", true, IDENT, 128),
                        List.of("查询某设备绑定的逻辑配方和机台配方映射及部署状态", "查某台机台挂载了哪些逻辑配方和 Machine Recipe", "反查设备配方映射及部署状态"),
                        queries::equipmentRecipeOverview),
                KIND_COMPOSITE, (data, ident) -> summarizeDetailWithSection(data, "设备", "条配方映射")));
        entries.add(new Registration(
                Capability.singleParameter(EDC_PLAN_DETAIL, "仅查询 EDC Plan 详情与当前量测项配置（不展开计算公式表达式）",
                        parameter("EDC Plan 标识（不含版本，必须原样取自用户问题）", true, IDENT, 128),
                        List.of("查询 EDC Plan 详情和当前量测项配置", "查看 EDC 计划包含哪些量测项"), queries::edcPlanDetail),
                KIND_SINGLE, (data, ident) -> summarizeDetailWithSection(data, "EDC 计划", "个量测项")));
        entries.add(new Registration(
                Capability.singleParameter(EDC_SPEC_DETAIL, "查询 EDC Specifications 详情及规格、控制、筛选上下限",
                        parameter("EDC Spec 标识（不含版本，必须原样取自用户问题）", true, IDENT, 128),
                        List.of("查询 EDC 规格上下限", "查看 EDC Spec 目标值与 Control/Screen/Spec 限值"), queries::edcSpecDetail),
                KIND_SINGLE, (data, ident) -> summarizeDetailWithSection(data, "EDC 规格", "个规格项")));
        entries.add(new Registration(
                Capability.singleParameter(EDC_FORMULA_DETAIL, "查询计算公式（Calculation Formula）表达式与输入输出类型",
                        parameter("Formula 标识（不含版本，必须原样取自用户问题）", true, IDENT, 128),
                        List.of("查询计算公式表达式", "查看 EDC Formula 定义"), queries::edcFormulaDetail),
                KIND_SINGLE, (data, ident) -> "找到计算公式 " + detailIdent(data, ident) + " 的定义，资料见下方。"));
        entries.add(new Registration(
                Capability.singleParameter(EDC_PLAN_FORMULA_OVERVIEW,
                        "组合查询 EDC Plan 量测项及其关联的计算公式表达式与部署状态（仅在用户明确提到计算公式或表达式时使用）",
                        parameter("EDC Plan 标识（不含版本，必须原样取自用户问题）", true, IDENT, 128),
                        List.of("查询 EDC 计划的量测项和计算公式", "关联查看 EDC Plan 与 Formula 表达式"), queries::edcPlanFormulaOverview),
                KIND_COMPOSITE, (data, ident) -> "EDC 计划 " + detailIdent(data, ident) + " 的量测项与计算公式关联见下方。"));
        return new Assembly(List.copyOf(entries));
    }

    private static Capability<String> versionedCapability(String id, String description, String paramDescription,
            List<String> hints, BiFunction<String, String, AgentQueryResult<?>> query) {
        return Capability.singleParameter(id, description, parameter(paramDescription, true, VERSIONED_IDENT, 141),
                hints, query);
    }

    private static Parameter parameter(String description, boolean required, String format, int maxLength) {
        var schema = ParameterSchema.string("^" + format + "$", required ? 1 : 0, maxLength);
        return new Parameter("ident", description, required, Pattern.compile(format), schema);
    }

    private static String detailIdent(AgentQueryResult<?> data, String fallback) {
        if (!data.rows().isEmpty() && data.rows().getFirst() instanceof MdsDetailProjections.DetailOverview overview) {
            return overview.ident();
        }
        return fallback;
    }

    private static String summarizeDetailWithSection(AgentQueryResult<?> data, String prefix, String unit) {
        if (!data.rows().isEmpty() && data.rows().getFirst() instanceof MdsDetailProjections.DetailOverview overview) {
            int count = overview.sections().isEmpty() ? 0 : overview.sections().getFirst().totalCount();
            return prefix + " " + overview.ident() + " 包含 " + count + " " + unit + "。";
        }
        return "找到 " + data.total() + " 条匹配记录。";
    }

    private static String summarizeDeployment(AgentQueryResult<?> data, String ident) {
        if (!data.rows().isEmpty() && data.rows().getFirst() instanceof MdsQueries.Flow flow) {
            return "流程 " + flow.ident() + " 的部署状态为" + DEPLOYMENT_STATES.getOrDefault(flow.state(), flow.state()) + "。";
        }
        return "找到 " + data.total() + " 条流程部署状态记录。";
    }

    private static String summarizeRelated(AgentQueryResult<?> data, String ident) {
        if (!data.rows().isEmpty() && data.rows().getFirst() instanceof MdsDetailProjections.DetailOverview overview) {
            int inUsed = overview.sections().size() > 0 ? overview.sections().get(0).totalCount() : 0;
            int using = overview.sections().size() > 1 ? overview.sections().get(1).totalCount() : 0;
            if (inUsed == 0 && using == 0) {
                return "已返回对象 " + overview.ident() + " 的关联报告：未发现被引用或上游依赖记录（MDS 关联接口不校验对象是否存在），明细见下方。";
            }
            return "对象 " + overview.ident() + " 的关联影响面：被引用 " + inUsed + " 条，上游依赖 " + using + " 条，明细见下方。";
        }
        return "未返回对象关联影响面记录。";
    }

    private record Registration(Capability<String> capability, String kind,
            BiFunction<AgentQueryResult<?>, String, String> summarizer) {

        private Registration {
            Objects.requireNonNull(capability, "capability");
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(summarizer, "summarizer");
        }

        private String id() {
            return capability.id();
        }

    }

    /** 运行期不含 handler 的只读业务元数据项。 */
    record CapabilityMeta(String id, String kind, BiFunction<AgentQueryResult<?>, String, String> summarizer) {

        CapabilityMeta {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(summarizer, "summarizer");
        }

    }

    /** 运行期注入给业务请求处理组件的只读元数据视图；不持有 catalog 或 raw handler。 */
    static final class Metadata {

        private final List<CapabilityDescription> descriptions;

        private final Map<String, CapabilityMeta> metaById;

        private Metadata(List<CapabilityDescription> descriptions, List<CapabilityMeta> metas) {
            this.descriptions = List.copyOf(descriptions);
            this.metaById = metas.stream().collect(Collectors.toUnmodifiableMap(CapabilityMeta::id, value -> value));
        }

        List<CapabilityDescription> descriptions() {
            return descriptions;
        }

        Set<String> capabilityIds() {
            return metaById.keySet();
        }

        CapabilityMeta meta(String id) {
            return metaById.get(id);
        }

        String scopeSummary() {
            return "当前可查 MDS 的最新版流程、流程详情与步骤总览、历史版本、部署状态、CPO 流程与操作步骤总览、设备主数据与列表、步骤主数据、产品主数据与默认流程总览、逻辑配方与机台配方映射及部署状态、EDC 计划/规格/公式及关联、变更单（CN）内容及 10 类建模对象关联影响面。";
        }

    }

    /** 仅限可信启动装配持有的目录装配结果，对外仅派生只读元数据与受限执行器。 */
    static final class Assembly {

        private final BusinessQueryCatalog<String> catalog;

        private final Metadata metadata;

        private Assembly(List<Registration> registrations) {
            this.catalog = new BusinessQueryCatalog<>(registrations.stream().map(Registration::capability).toList());
            var metas = registrations.stream()
                .map(reg -> new CapabilityMeta(reg.id(), reg.kind(), reg.summarizer()))
                .toList();
            this.metadata = new Metadata(this.catalog.descriptions(), metas);
        }

        Metadata metadata() {
            return metadata;
        }

        PlannerBusinessQueryExecutor<String> plannerExecutor() {
            return catalog.plannerExecutor();
        }

        ScopedBusinessQueryExecutor<String> exposedExecutor(Set<String> exposedCapabilityIds) {
            return catalog.exposedExecutor(exposedCapabilityIds);
        }

    }

}
