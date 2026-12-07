package quick.start.boot.mdsassistant;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.stream.Collectors;

import quick.start.boot.agentplatform.core.AgentQueryResult;
import quick.start.boot.agentplatform.core.BusinessQueryCatalog;
import quick.start.boot.agentplatform.core.BusinessQueryCatalog.CapabilityDescription;
import quick.start.boot.agentplatform.core.PlannerBusinessQueryExecutor;
import quick.start.boot.agentplatform.core.ScopedBusinessQueryExecutor;

import static quick.start.boot.mdsassistant.MdsQueryContract.detailIdent;

/**
 * 全部 MDS 能力共用契约装配：启动期同时构建框架 {@link BusinessQueryCatalog} 与不含 handler 的只读业务元数据视图。
 */
final class MdsCapabilityCatalog {

    static final String LATEST_FLOW = "flow.latest";

    static final String FLOW_DETAIL = "flow.detail";

    static final String FLOW_VERSIONS = "flow.versions";

    static final String FLOW_DEPLOYMENT = "flow.deployment";

    static final String FLOW_STEP_OVERVIEW = "flow.step.overview";

    static final String EQUIPMENT_MASTER = "equipment.master";

    static final String STEP_MASTER = "step.master";

    static final String CPO_FLOW_DETAIL = "cpo.flow.detail";

    static final String CPO_OPERATION_OVERVIEW = "cpo.operation.overview";

    static final String CPO_LRCP_EDC_OVERVIEW = "cpo.lrcp.edc.overview";

    static final String CN_OVERVIEW = "cn.overview";

    static final String CN_IMPACT_OVERVIEW = "cn.impact.overview";

    static final String OBJECT_RELATED = "object.related";

    static final String ROUTE_DETAIL = "route.detail";

    static final String ROUTE_STEP_OVERVIEW = "route.step.overview";

    static final String ROUTE_HISTORY = "route.history";

    static final String RECIPE_DETAIL = "recipe.detail";

    static final String PRODUCT_MASTER = "product.master";

    static final String PRODUCT_PROCESS_OVERVIEW = "product.process.overview";

    static final String LRCP_DETAIL = "lrcp.detail";

    static final String LRCP_EQUIPMENT_OVERVIEW = "lrcp.equipment.overview";

    static final String LRCP_EDC_OVERVIEW = "lrcp.edc.overview";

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

    private static final Map<String, String> DEPLOYMENT_STATES = Map.of("", "未返回状态", "Deployed", "已部署", "WaitForDeploy",
            "待部署", "Deploying", "部署中", "FailToDeploy", "部署失败");

    private MdsCapabilityCatalog() {
    }

    static Assembly assemble(MdsQueries queries) {
        var entries = new ArrayList<MdsQueryContract>();
        entries.add(MdsQueryContract.targeted(LATEST_FLOW, "按指定流程 ID 查询最新版流程", MdsQueryContract.Shape.OBJECT_LIST,
                MdsQueryContract.identifier("流程 ID（定向查询必填）"), List.of("查询指定流程的最新版"), queries::flows,
                (data, ident) -> "找到 " + data.total() + " 条最新版流程。"));
        entries.add(MdsQueryContract.targeted(FLOW_DETAIL, "仅查询指定流程版本的基础概览与操作编号清单（不含步骤名称、能力、类型或部署状态）",
                MdsQueryContract.Shape.OBJECT_DETAIL,
                MdsQueryContract.object(MdsObjectType.PROCESS, "完整流程标识（格式：ID.版本号，必须原样取自用户问题）"),
                List.of("查询流程详情", "查询流程基础概览", "查询流程操作数量"), queries::flowDetail,
                (data, ident) -> summarizeDetailWithSection(data, "流程", "个操作")));
        entries.add(MdsQueryContract.targeted(FLOW_STEP_OVERVIEW, "组合查询流程的操作和步骤总览（含每个步骤的名称、能力、类型和部署状态）",
                MdsQueryContract.Shape.FIXED_COMPOSITE,
                MdsQueryContract.object(MdsObjectType.PROCESS, "完整流程标识（格式：ID.版本号，必须原样取自用户问题）"),
                List.of("查询流程有哪些步骤", "查询流程的操作和步骤总览", "查询每个步骤的名称、能力、类型或部署状态"), queries::flowStepOverview,
                (data, ident) -> "流程 " + detailIdent(data, ident) + " 的步骤和步骤主数据见下方。"));
        entries.add(MdsQueryContract.targeted(FLOW_VERSIONS, "列出同一流程的历史和当前版本及部署状态", MdsQueryContract.Shape.OBJECT_LIST,
                MdsQueryContract.identifier("流程 ID（不含版本，必须原样取自用户问题）"), List.of("查询某流程有哪些版本", "查询流程历史版本"),
                queries::flowVersions, (data, ident) -> "流程 " + ident + " 有 " + data.total() + " 个可见版本。"));
        entries
            .add(MdsQueryContract.targeted(FLOW_DEPLOYMENT, "查询指定流程版本是否已部署、当前部署状态", MdsQueryContract.Shape.OBJECT_LIST,
                    MdsQueryContract.object(MdsObjectType.PROCESS, "完整流程标识（格式：ID.版本号，必须原样取自用户问题）"),
                    List.of("查询指定版本是否已经部署", "查询流程部署状态"), queries::flowDeployment,
                    MdsCapabilityCatalog::summarizeDeployment));
        entries.addAll(MdsMasterData.contracts(queries));
        entries.add(MdsQueryContract.targeted(EQUIPMENT_MASTER, "按设备 ID 查询单台设备主数据、所属工厂和设备种类",
                MdsQueryContract.Shape.OBJECT_DETAIL,
                MdsQueryContract.object(MdsObjectType.EQUIPMENT, "设备 ID（不含版本，必须原样取自用户问题）"),
                List.of("查询设备所属工厂", "查询设备类别", "查询设备主数据"), queries::equipment,
                (data, ident) -> "找到设备 " + detailIdent(data, ident) + " 的主数据，资料见下方。"));
        entries.add(MdsQueryContract.targeted(STEP_MASTER, "查询单个步骤主数据的步骤名称、能力、类型和部署状态",
                MdsQueryContract.Shape.OBJECT_DETAIL,
                MdsQueryContract.object(MdsObjectType.STEP, "完整步骤标识（格式：ID.版本号，必须原样取自用户问题）"),
                List.of("查询步骤名称", "查询步骤主数据", "查询步骤能力、类型或部署状态"), queries::stepMaster,
                (data, ident) -> "找到步骤 " + detailIdent(data, ident) + " 的主数据，资料见下方。"));
        entries.add(MdsQueryContract.targeted(CPO_FLOW_DETAIL, "查询指定 CPO 流程及其对应操作、route、step、recipe、EDC 和对应操作配置",
                MdsQueryContract.Shape.OBJECT_DETAIL,
                MdsQueryContract.object(MdsObjectType.PROCESS, "完整 CPO 流程标识（格式：ID.版本号）"),
                List.of("查询 CPO 流程详情", "查询对应工艺流程操作配置", "查看流程的 route 和 EDC 配置"), queries::cpoFlowDetail,
                (data, ident) -> summarizeDetailWithSection(data, "CPO 流程", "个对应操作")));
        entries.add(MdsQueryContract.targeted(CPO_LRCP_EDC_OVERVIEW,
                "组合查询指定 CPO 流程操作实际配置的逻辑配方 LRCP、EDC Plan 与 Spec 详情（不递归展开）", MdsQueryContract.Shape.FIXED_COMPOSITE,
                MdsQueryContract.object(MdsObjectType.PROCESS, "完整 CPO 流程标识（格式：ID.版本号）"),
                List.of("查看 CPO 配置的逻辑配方和 EDC 详情", "查询对应操作关联的 LRCP 与 EDC 计划规格"), queries::cpoLrcpEdcOverview,
                (data, ident) -> "CPO 流程 " + detailIdent(data, ident) + " 的逻辑配方与 EDC 配置详情见下方。"));
        entries.add(MdsQueryContract.targeted(CPO_OPERATION_OVERVIEW, "组合查询 CPO 操作配置和对应步骤主数据，按 MDS 返回的 stepIdent 关联",
                MdsQueryContract.Shape.FIXED_COMPOSITE,
                MdsQueryContract.object(MdsObjectType.PROCESS, "完整 CPO 流程标识（格式：ID.版本号）"),
                List.of("查询 CPO 每个操作对应的步骤、route 和配置", "查看对应操作的步骤能力及部署状态"), queries::cpoOperationOverview,
                (data, ident) -> "CPO 流程 " + detailIdent(data, ident) + " 的操作配置与步骤主数据见下方。"));
        entries.add(MdsQueryContract.targeted(CN_OVERVIEW, "查询指定变更单（Change Notice）状态及其绑定的建模对象清单",
                MdsQueryContract.Shape.FIXED_COMPOSITE,
                MdsQueryContract.object(MdsObjectType.CN, "变更单编号（不含版本，必须原样取自用户问题）"),
                List.of("查询变更单内容", "查看 CN 单绑定了哪些对象和部署状态"), queries::changeNoticeOverview,
                (data, ident) -> summarizeDetailWithSection(data, "变更单", "个绑定对象")));
        entries.add(MdsQueryContract.targeted(CN_IMPACT_OVERVIEW, "查询指定变更单绑定对象的一层引用与被引用影响面，最多展开 10 个白名单对象",
                MdsQueryContract.Shape.FIXED_COMPOSITE,
                MdsQueryContract.object(MdsObjectType.CN, "变更单编号（不含版本，必须原样取自用户问题）"),
                List.of("分析 CN 绑定对象被谁引用", "查询变更单绑定对象的依赖和一层影响面"), queries::cnImpactOverview,
                (data, ident) -> "变更单 " + detailIdent(data, ident) + " 的绑定对象一层影响面见下方。"));
        entries.add(MdsQueryContract
            .related(OBJECT_RELATED, "查询指定建模对象的上游依赖（Using）与被谁引用（InUsed）影响面", MdsQueryContract.relatedTarget(
                    "对象类型，严格按术语映射：product(产品)/process(流程)/route(路径)/step(步骤)/equipment(设备，不含配方)/lrcp(逻辑配方)/recipe(机台配方或Machine Recipe)/edc_plan(EDC计划)/edc_spec(EDC规格)/cn(变更单)",
                    "对象标识（保持用户原话，不擅自补版本或命名空间）"),
                    List.of("查询某个步骤、设备、流程、产品、逻辑配方、机台配方、EDC 或变更单被谁引用或使用", "分析建模对象的关联影响面与上游依赖"),
                    (token, args) -> queries.objectRelated(token, args.get("objectType"), args.get("ident")),
                    MdsCapabilityCatalog::summarizeRelated));
        entries.add(MdsQueryContract.targeted(PRODUCT_MASTER, "按产品完整标识查询产品主数据、产品组、制造层、默认流程与部署状态",
                MdsQueryContract.Shape.OBJECT_DETAIL,
                MdsQueryContract.object(MdsObjectType.PRODUCT, "完整产品标识（格式：ID.版本号，必须原样取自用户问题）"),
                List.of("查询产品主数据", "查询某产品绑定的默认流程和光罩集"), queries::productMaster,
                (data, ident) -> "找到产品 " + detailIdent(data, ident) + " 的主数据，资料见下方。"));
        entries.add(MdsQueryContract.targeted(PRODUCT_PROCESS_OVERVIEW, "组合查询产品主数据、默认工艺流程及对应步骤主数据",
                MdsQueryContract.Shape.FIXED_COMPOSITE,
                MdsQueryContract.object(MdsObjectType.PRODUCT, "完整产品标识（格式：ID.版本号，必须原样取自用户问题）"),
                List.of("查询某产品对应的默认流程及所有步骤状态", "查看产品绑定的流程步骤总览"), queries::productProcessOverview,
                (data, ident) -> "产品 " + detailIdent(data, ident) + " 的默认流程与步骤总览见下方。"));
        entries.add(MdsQueryContract.targeted(LRCP_DETAIL, "查询逻辑配方（Logical Recipe）详情、默认配方设置与特殊机台设置（含关联 EDC）",
                MdsQueryContract.Shape.OBJECT_DETAIL,
                MdsQueryContract.object(MdsObjectType.LRCP, "LRCP 标识（保持用户原话，不擅自补 .0）"),
                List.of("查询逻辑配方详情", "查看 LRCP 默认设置和特殊机台设置及关联 EDC"), queries::lrcpDetail,
                (data, ident) -> "找到逻辑配方 " + detailIdent(data, ident) + " 的详情与配方设置，见下方。"));
        entries.add(MdsQueryContract.targeted(LRCP_EDC_OVERVIEW,
                "组合查询指定逻辑配方实际关联的 EDC Plan 量测项和 EDC Spec 规格上下限；不继续展开公式或其他对象", MdsQueryContract.Shape.FIXED_COMPOSITE,
                MdsQueryContract.object(MdsObjectType.LRCP, "LRCP 标识（保持用户原话，不擅自补 .0）"),
                List.of("查看逻辑配方关联 EDC 计划及规格明细", "查询 LRCP 的量测项和规格上下限"), queries::lrcpEdcOverview,
                (data, ident) -> "逻辑配方 " + detailIdent(data, ident) + " 的 EDC 计划与规格关联见下方。"));
        entries.add(MdsQueryContract.targeted(LRCP_EQUIPMENT_OVERVIEW, "按逻辑配方（LRCP）查询机台配方映射及部署状态",
                MdsQueryContract.Shape.FIXED_COMPOSITE,
                MdsQueryContract.object(MdsObjectType.LRCP, "LRCP 标识（保持用户原话，不擅自补 .0）"),
                List.of("查询某逻辑配方在各机台的配方映射与部署状态", "查 LRCP 关联的机台与 Machine Recipe"), queries::lrcpEquipmentOverview,
                (data, ident) -> summarizeDetailWithSection(data, "逻辑配方", "条机台配方映射")));
        entries.add(MdsQueryContract.targeted(EQUIPMENT_RECIPE_OVERVIEW,
                "按设备 ID 反查该设备/机台绑定的逻辑配方（LRCP）、机台配方（Machine Recipe）映射及部署状态", MdsQueryContract.Shape.FIXED_COMPOSITE,
                MdsQueryContract.object(MdsObjectType.EQUIPMENT, "设备 ID（不含版本，必须原样取自用户问题）"),
                List.of("查询某设备绑定的逻辑配方和机台配方映射及部署状态", "查某台机台挂载了哪些逻辑配方和 Machine Recipe", "反查设备配方映射及部署状态"),
                queries::equipmentRecipeOverview, (data, ident) -> summarizeDetailWithSection(data, "设备", "条配方映射")));
        entries.add(MdsQueryContract.targeted(EDC_PLAN_DETAIL, "仅查询 EDC Plan 详情与当前量测项配置（不展开计算公式表达式）",
                MdsQueryContract.Shape.OBJECT_DETAIL,
                MdsQueryContract.object(MdsObjectType.EDC_PLAN, "EDC Plan 标识（不含版本，必须原样取自用户问题）"),
                List.of("查询 EDC Plan 详情和当前量测项配置", "查看 EDC 计划包含哪些量测项"), queries::edcPlanDetail,
                (data, ident) -> summarizeDetailWithSection(data, "EDC 计划", "个量测项")));
        entries.add(MdsQueryContract.targeted(EDC_SPEC_DETAIL, "查询 EDC Specifications 详情及规格、控制、筛选上下限",
                MdsQueryContract.Shape.OBJECT_DETAIL,
                MdsQueryContract.object(MdsObjectType.EDC_SPEC, "EDC Spec 标识（不含版本，必须原样取自用户问题）"),
                List.of("查询 EDC 规格上下限", "查看 EDC Spec 目标值与 Control/Screen/Spec 限值"), queries::edcSpecDetail,
                (data, ident) -> summarizeDetailWithSection(data, "EDC 规格", "个规格项")));
        entries.add(MdsQueryContract.targeted(EDC_FORMULA_DETAIL, "查询计算公式（Calculation Formula）表达式与输入输出类型",
                MdsQueryContract.Shape.OBJECT_DETAIL,
                MdsQueryContract.object(MdsObjectType.FORMULA, "Formula 标识（不含版本，必须原样取自用户问题）"),
                List.of("查询计算公式表达式", "查看 EDC Formula 定义"), queries::edcFormulaDetail,
                (data, ident) -> "找到计算公式 " + detailIdent(data, ident) + " 的定义，资料见下方。"));
        entries.add(MdsQueryContract.targeted(EDC_PLAN_FORMULA_OVERVIEW,
                "组合查询 EDC Plan 量测项及其关联的计算公式表达式与部署状态（仅在用户明确提到计算公式或表达式时使用）", MdsQueryContract.Shape.FIXED_COMPOSITE,
                MdsQueryContract.object(MdsObjectType.EDC_PLAN, "EDC Plan 标识（不含版本，必须原样取自用户问题）"),
                List.of("查询 EDC 计划的量测项和计算公式", "关联查看 EDC Plan 与 Formula 表达式"), queries::edcPlanFormulaOverview,
                (data, ident) -> "EDC 计划 " + detailIdent(data, ident) + " 的量测项与计算公式关联见下方。"));
        entries.add(MdsQueryContract.targeted(ROUTE_DETAIL, "查询指定 Route 路径版本详情、操作与默认配方/EDC 引用（不展开关联对象详情）",
                MdsQueryContract.Shape.OBJECT_DETAIL,
                MdsQueryContract.object(MdsObjectType.ROUTE, "完整 Route 标识（格式：ID.版本号）"),
                List.of("查询 Route 路径详情", "查看路径操作与默认配置"), queries::routeDetail,
                (data, ident) -> summarizeDetailWithSection(data, "路径", "个操作")));
        entries.add(MdsQueryContract.targeted(ROUTE_HISTORY, "查询指定 Route 最近一页操作历史，不展开历史快照或文件",
                MdsQueryContract.Shape.BOUNDED_HISTORY,
                MdsQueryContract.object(MdsObjectType.ROUTE, "Route 完整标识（格式：ID.版本号）"),
                List.of("查询 Route 操作历史", "查看路径最近修改记录"), queries::routeHistory,
                (data, ident) -> summarizeRouteHistory(data)));
        entries.add(MdsQueryContract.targeted(ROUTE_STEP_OVERVIEW, "组合查询指定 Route 路径版本的操作及关联 Step 主数据、能力、类型和部署状态",
                MdsQueryContract.Shape.FIXED_COMPOSITE,
                MdsQueryContract.object(MdsObjectType.ROUTE, "完整 Route 标识（格式：ID.版本号）"),
                List.of("查询 Route 关联的步骤主数据与状态", "查看路径操作与步骤能力总览"), queries::routeStepOverview,
                (data, ident) -> "路径 " + detailIdent(data, ident) + " 的操作与步骤总览见下方。"));
        entries.add(MdsQueryContract.targeted(RECIPE_DETAIL, "查询指定机台配方（Machine Recipe）详情及配置的设备 ID（不含配方文件或逻辑配方映射）",
                MdsQueryContract.Shape.OBJECT_DETAIL,
                MdsQueryContract.object(MdsObjectType.RECIPE,
                        "Machine Recipe 标识；保留用户给出的命名空间与版本，如 Fab.RCP.0；RCP.版本号缺少命名空间需澄清"),
                List.of("查询机台配方详情", "查看 Machine Recipe 配置的设备"), queries::recipeDetail,
                (data, ident) -> summarizeDetailWithSection(data, "机台配方", "台配置设备")));
        return new Assembly(List.copyOf(entries), queries.recipeVersionControl);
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

    private static String summarizeRouteHistory(AgentQueryResult<?> data) {
        if (!data.rows().isEmpty() && data.rows().getFirst() instanceof MdsDetailProjections.DetailOverview overview) {
            int count = overview.sections().isEmpty() ? 0 : overview.sections().getFirst().totalCount();
            int returned = Integer.parseInt(overview.fields()
                .stream()
                .filter(field -> "本次返回数".equals(field.label()))
                .findFirst()
                .orElseThrow()
                .value());
            return "Route " + overview.ident() + " 有 " + count + " 条历史记录，本次返回 " + returned + " 条，明细见下方。";
        }
        return "未返回 Route 历史记录。";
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

    /** 运行期不含 handler 的只读业务元数据项。 */
    record CapabilityMeta(String id, MdsQueryContract.Shape shape,
            BiFunction<AgentQueryResult<?>, String, String> summarizer) {

        CapabilityMeta {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(shape, "shape");
            Objects.requireNonNull(summarizer, "summarizer");
        }

        String kind() {
            return shape.kind();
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
            return "当前目录登记 " + descriptions.size() + " 项 MDS 定向只读查询能力，全局查询关闭。支持的能力："
                    + descriptions.stream()
                        .map(description -> description.description() + "（" + description.id() + "）")
                        .collect(Collectors.joining("；"))
                    + "。参数与说明可通过助手能力目录查看。";
        }

    }

    /** 仅限可信启动装配持有的目录装配结果，对外仅派生只读元数据与受限执行器。 */
    static final class Assembly {

        private final BusinessQueryCatalog<String> catalog;

        private final Metadata metadata;

        Assembly(List<MdsQueryContract> registrations, boolean recipeVersionControl) {
            var contractsById = registrations.stream()
                .collect(Collectors.toUnmodifiableMap(MdsQueryContract::id, value -> value));
            this.catalog = new BusinessQueryCatalog<>(registrations.stream().map(MdsQueryContract::capability).toList(),
                    plan -> contractsById.get(plan.capability()).validate(plan.arguments(), recipeVersionControl));
            var metas = registrations.stream()
                .map(reg -> new CapabilityMeta(reg.id(), reg.shape(), reg.summarizer()))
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
