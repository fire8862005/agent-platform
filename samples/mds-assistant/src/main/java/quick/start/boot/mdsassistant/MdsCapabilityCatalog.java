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
import quick.start.boot.agentplatform.core.BusinessQueryCatalog.Parameter;

/**
 * MDS 能力单一定义来源：同时装配框架 {@link BusinessQueryCatalog} 与业务层分类/摘要索引，不另建平行注册表。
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

    private static final String IDENT = MdsObjectType.SEGMENT_REGEX;

    private static final String VERSIONED_IDENT = IDENT + "\\." + MdsObjectType.VERSION_REGEX;

    private static final String LRCP_IDENT = IDENT + "(\\." + MdsObjectType.VERSION_REGEX + ")?";

    private static final String RELATED_IDENT = IDENT + "(\\." + IDENT + "){0,2}";

    private static final Map<String, String> DEPLOYMENT_STATES = Map.of("", "未返回状态", "Deployed", "已部署", "WaitForDeploy",
            "待部署", "Deploying", "部署中", "FailToDeploy", "部署失败");

    static final Set<String> KNOWN_BUSINESS_CAPABILITY_IDS = Set.of(LATEST_FLOW, FLOW_DETAIL, FLOW_VERSIONS,
            FLOW_DEPLOYMENT, FLOW_STEP_OVERVIEW, EQUIPMENT_MASTER, EQUIPMENT_LIST, STEP_MASTER, CPO_FLOW_DETAIL,
            CPO_OPERATION_OVERVIEW, CN_OVERVIEW, OBJECT_RELATED, PRODUCT_MASTER, PRODUCT_PROCESS_OVERVIEW, LRCP_DETAIL,
            LRCP_EQUIPMENT_OVERVIEW, EQUIPMENT_RECIPE_OVERVIEW, EDC_PLAN_DETAIL, EDC_SPEC_DETAIL, EDC_FORMULA_DETAIL,
            EDC_PLAN_FORMULA_OVERVIEW);

    private MdsCapabilityCatalog() {
    }

    static Registry createRegistry(MdsQueries queries) {
        var specs = new ArrayList<Spec>();
        specs.add(new Spec(
                Capability.singleParameter(LATEST_FLOW, "查询或统计最新版流程，可限定流程 ID", parameter("流程 ID，可省略", false, IDENT),
                        List.of("查询最新版流程", "统计当前最新版流程数量"), queries::flows),
                KIND_SINGLE, (data, ident) -> "找到 " + data.total() + " 条最新版流程。"));
        specs.add(new Spec(
                versionedCapability(FLOW_DETAIL, "查询指定版本的流程概览、操作数量或步骤列表", "完整流程标识（含版本），例如 B08DDFOXDWOXB.0",
                        List.of("查询流程概览", "查询流程操作数量", "查看流程操作标识"), queries::flowDetail),
                KIND_SINGLE, (data, ident) -> summarizeDetailWithSection(data, "流程", "个操作")));
        specs.add(new Spec(
                versionedCapability(FLOW_STEP_OVERVIEW, "查询指定流程的操作、步骤名称、能力、类型和部署状态", "完整流程标识（含版本），例如 B08DDFOXDWOXB.0",
                        List.of("查询流程有哪些步骤", "查询每个步骤的能力、类型或部署状态"), queries::flowStepOverview),
                KIND_COMPOSITE, (data, ident) -> "流程 " + detailIdent(data, ident) + " 的步骤和步骤主数据见下方。"));
        specs.add(new Spec(
                Capability.singleParameter(FLOW_VERSIONS, "列出同一流程的历史和当前版本及部署状态",
                        parameter("流程 ID（不含版本），例如 B08DDFOXDWOXB", true, IDENT), List.of("查询某流程有哪些版本", "查询流程历史版本"),
                        queries::flowVersions),
                KIND_SINGLE, (data, ident) -> "流程 " + ident + " 有 " + data.total() + " 个可见版本。"));
        specs.add(new Spec(
                versionedCapability(FLOW_DEPLOYMENT, "查询指定版本是否已部署、当前部署状态", "完整流程标识（含版本），例如 B08DDFOXDWOXB.0",
                        List.of("查询指定版本是否已经部署", "查询流程部署状态"), queries::flowDeployment),
                KIND_SINGLE, MdsCapabilityCatalog::summarizeDeployment));
        specs.add(new Spec(
                Capability.singleParameter(EQUIPMENT_MASTER, "按设备 ID 查询设备主数据、所属工厂和设备种类",
                        parameter("设备 ID，例如 ACME_MESA_EQP01", true, IDENT), List.of("查询设备所属工厂", "查询设备类别", "查询设备主数据"),
                        queries::equipment),
                KIND_SINGLE, (data, ident) -> "找到设备 " + detailIdent(data, ident) + " 的主数据，资料见下方。"));
        specs.add(new Spec(
                new Capability<>(EQUIPMENT_LIST, "查询当前账号可见的设备主数据列表", List.of(), List.of("查询设备列表"),
                        (token, args) -> queries.equipmentList(token)),
                KIND_SINGLE, (data, ident) -> "找到 " + data.total() + " 条可见设备记录。"));
        specs.add(new Spec(
                versionedCapability(STEP_MASTER, "查询指定步骤的步骤名称、能力、类型和部署状态", "完整步骤标识，例如 ACME_NOR_MEAS02.0",
                        List.of("查询步骤名称", "查询步骤能力、类型或部署状态"), queries::stepMaster),
                KIND_SINGLE, (data, ident) -> "找到步骤 " + detailIdent(data, ident) + " 的主数据，资料见下方。"));
        specs.add(new Spec(
                versionedCapability(CPO_FLOW_DETAIL, "查询指定 CPO 流程及其对应操作、route、step、recipe、EDC 和对应操作配置",
                        "完整 CPO 流程标识（含版本）", List.of("查询 CPO 流程详情", "查询对应工艺流程操作配置", "查看流程的 route 和 EDC 配置"),
                        queries::cpoFlowDetail),
                KIND_SINGLE, (data, ident) -> summarizeDetailWithSection(data, "CPO 流程", "个对应操作")));
        specs.add(new Spec(
                versionedCapability(CPO_OPERATION_OVERVIEW, "组合查询 CPO 操作配置和对应步骤主数据，按 MDS 返回的 stepIdent 关联",
                        "完整 CPO 流程标识（含版本）", List.of("查询 CPO 每个操作对应的步骤、route 和配置", "查看对应操作的步骤能力及部署状态"),
                        queries::cpoOperationOverview),
                KIND_COMPOSITE, (data, ident) -> "CPO 流程 " + detailIdent(data, ident) + " 的操作配置与步骤主数据见下方。"));
        specs.add(new Spec(
                Capability.singleParameter(CN_OVERVIEW, "查询指定变更单（Change Notice）状态及其绑定的建模对象清单",
                        parameter("变更单编号（不含版本），例如 CN_2026_001", true, IDENT), List.of("查询变更单内容", "查看 CN 单绑定了哪些对象和部署状态"),
                        queries::changeNoticeOverview),
                KIND_COMPOSITE, (data, ident) -> summarizeDetailWithSection(data, "变更单", "个绑定对象")));
        specs.add(new Spec(
                new Capability<>(OBJECT_RELATED, "查询指定建模对象的上游依赖（Using）与被谁引用（InUsed）影响面",
                        List.of(new Parameter("objectType",
                                "对象类型，仅限 product/process/route/step/equipment/lrcp/recipe/edc_plan/edc_spec/cn", true,
                                Pattern.compile(MdsObjectType.RELATED_TYPE_REGEX)),
                                parameter("对象标识（保持用户原话，不擅自补版本或命名空间）", true, RELATED_IDENT)),
                        List.of("查询某个步骤、设备、流程、产品、配方、EDC 或变更单被谁引用", "分析修改某个建模对象的影响面与上游依赖"),
                        (token, args) -> queries.objectRelated(token, args.get("objectType"), args.get("ident"))),
                KIND_CROSS_CUTTING, MdsCapabilityCatalog::summarizeRelated));
        specs.add(new Spec(
                versionedCapability(PRODUCT_MASTER, "按产品完整标识查询产品主数据、产品组、制造层、默认流程与部署状态", "完整产品标识（含版本），例如 PROD_A.0",
                        List.of("查询产品主数据", "查询某产品绑定的默认流程和光罩集"), queries::productMaster),
                KIND_SINGLE, (data, ident) -> "找到产品 " + detailIdent(data, ident) + " 的主数据，资料见下方。"));
        specs.add(new Spec(
                versionedCapability(PRODUCT_PROCESS_OVERVIEW, "组合查询产品主数据、默认工艺流程及对应步骤主数据", "完整产品标识（含版本），例如 PROD_A.0",
                        List.of("查询某产品对应的默认流程及所有步骤状态", "查看产品绑定的流程步骤总览"), queries::productProcessOverview),
                KIND_COMPOSITE, (data, ident) -> "产品 " + detailIdent(data, ident) + " 的默认流程与步骤总览见下方。"));
        specs.add(new Spec(
                Capability.singleParameter(LRCP_DETAIL, "查询逻辑配方（Logical Recipe）详情、默认配方设置与特殊机台设置（含关联 EDC）",
                        parameter("LRCP 标识（保持用户原话，不擅自补 .0）", true, LRCP_IDENT),
                        List.of("查询逻辑配方详情", "查看 LRCP 默认设置和特殊机台设置及关联 EDC"), queries::lrcpDetail),
                KIND_SINGLE, (data, ident) -> "找到逻辑配方 " + detailIdent(data, ident) + " 的详情与配方设置，见下方。"));
        specs.add(new Spec(Capability.singleParameter(LRCP_EQUIPMENT_OVERVIEW, "按逻辑配方（LRCP）查询机台配方映射及部署状态",
                parameter("LRCP 标识（保持用户原话，不擅自补 .0）", true, LRCP_IDENT),
                List.of("查询某逻辑配方在各机台的配方映射与部署状态", "查 LRCP 关联的机台与 Machine Recipe"), queries::lrcpEquipmentOverview),
                KIND_COMPOSITE, (data, ident) -> summarizeDetailWithSection(data, "逻辑配方", "条机台配方映射")));
        specs.add(new Spec(
                Capability.singleParameter(EQUIPMENT_RECIPE_OVERVIEW, "按设备 ID 反查该机台绑定的逻辑配方、机台配方映射及部署状态",
                        parameter("设备 ID，例如 ACME_MESA_EQP01", true, IDENT),
                        List.of("查询某台设备挂载了哪些逻辑配方和机台配方", "反查设备配方映射及部署状态"), queries::equipmentRecipeOverview),
                KIND_COMPOSITE, (data, ident) -> summarizeDetailWithSection(data, "设备", "条配方映射")));
        specs.add(new Spec(
                Capability.singleParameter(EDC_PLAN_DETAIL, "查询 EDC Plan 详情及量测数据项配置",
                        parameter("EDC Plan 标识（不含版本）", true, IDENT), List.of("查询 EDC 计划详情", "查看 EDC Plan 包含哪些量测项和公式引用"),
                        queries::edcPlanDetail),
                KIND_SINGLE, (data, ident) -> summarizeDetailWithSection(data, "EDC 计划", "个量测项")));
        specs.add(new Spec(
                Capability.singleParameter(EDC_SPEC_DETAIL, "查询 EDC Specifications 详情及规格、控制、筛选上下限",
                        parameter("EDC Spec 标识（不含版本）", true, IDENT),
                        List.of("查询 EDC 规格上下限", "查看 EDC Spec 目标值与 Control/Screen/Spec 限值"), queries::edcSpecDetail),
                KIND_SINGLE, (data, ident) -> summarizeDetailWithSection(data, "EDC 规格", "个规格项")));
        specs.add(new Spec(
                Capability.singleParameter(EDC_FORMULA_DETAIL, "查询计算公式（Calculation Formula）表达式与输入输出类型",
                        parameter("Formula 标识（不含版本）", true, IDENT), List.of("查询计算公式表达式", "查看 EDC Formula 定义"),
                        queries::edcFormulaDetail),
                KIND_SINGLE, (data, ident) -> "找到计算公式 " + detailIdent(data, ident) + " 的定义，资料见下方。"));
        specs.add(new Spec(Capability.singleParameter(EDC_PLAN_FORMULA_OVERVIEW, "组合查询 EDC Plan 量测项及其引用的计算公式表达式与部署状态",
                parameter("EDC Plan 标识（不含版本）", true, IDENT),
                List.of("查询 EDC 计划下各量测项用到的计算公式", "关联查看 EDC Plan 与 Formula 表达式"), queries::edcPlanFormulaOverview),
                KIND_COMPOSITE, (data, ident) -> "EDC 计划 " + detailIdent(data, ident) + " 的量测项与计算公式关联见下方。"));
        return new Registry(List.copyOf(specs));
    }

    static BusinessQueryCatalog<String> create(MdsQueries queries) {
        return createRegistry(queries).catalog();
    }

    private static Capability<String> versionedCapability(String id, String description, String paramDescription,
            List<String> hints, BiFunction<String, String, AgentQueryResult<?>> query) {
        return Capability.singleParameter(id, description, parameter(paramDescription, true, VERSIONED_IDENT), hints,
                query);
    }

    private static Parameter parameter(String description, boolean required, String format) {
        return new Parameter("ident", description, required, Pattern.compile(format));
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

    record Spec(Capability<String> capability, String kind,
            BiFunction<AgentQueryResult<?>, String, String> summarizer) {

        Spec {
            Objects.requireNonNull(capability, "capability");
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(summarizer, "summarizer");
        }

        String id() {
            return capability.id();
        }

    }

    static final class Registry {

        private final List<Spec> specs;

        private final Map<String, Spec> byId;

        private final BusinessQueryCatalog<String> catalog;

        Registry(List<Spec> specs) {
            this.specs = List.copyOf(specs);
            this.byId = this.specs.stream().collect(Collectors.toUnmodifiableMap(Spec::id, spec -> spec));
            this.catalog = new BusinessQueryCatalog<>(this.specs.stream().map(Spec::capability).toList());
        }

        List<Spec> specs() {
            return specs;
        }

        Spec spec(String id) {
            return byId.get(id);
        }

        BusinessQueryCatalog<String> catalog() {
            return catalog;
        }

        String scopeSummary() {
            return "当前可查 MDS 的最新版流程、流程详情与步骤总览、历史版本、部署状态、CPO 流程与操作步骤总览、设备主数据与列表、步骤主数据、产品主数据与默认流程总览、逻辑配方与机台配方映射及部署状态、EDC 计划/规格/公式及关联、变更单（CN）内容及 10 类建模对象关联影响面。";
        }

    }

}
