package quick.start.boot.mdsassistant;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/**
 * MDS 业务应用专属展示投影层（纯函数，无 HTTP/I/O 副作用）。
 * <p>
 * 消费完整未截断的领域读模型与纯函数关联结果，仅在此边界生成白名单字段、中文列、展示截断与提示文案。
 */
final class MdsDetailProjections {

    static final int DEFAULT_SECTION_DISPLAY_LIMIT = 50;

    static final int RELATED_SECTION_DISPLAY_LIMIT = 30;

    static final String STATUS_FOUND = "已找到";

    static final String STATUS_REPORT_RETURNED = "报告已返回";

    static final String STATUS_EXISTENCE_UNVERIFIED = "存在性未核验";

    private MdsDetailProjections() {
    }

    static DetailOverview projectEquipmentDetail(MdsQueries.EquipmentReadModel equipment) {
        return new DetailOverview(equipment.ident(),
                List.of(new Field("设备标识", equipment.ident()), new Field("所属工厂", equipment.fabIdent()),
                        new Field("设备种类", equipment.eqpKind()), new Field("设备类别", equipment.eqpCategory()),
                        new Field("主数据部署状态", equipment.curSetupState())),
                List.of(), List.of());
    }

    static DetailOverview projectStepDetail(MdsQueries.StepMaster step) {
        return new DetailOverview(step.ident(),
                List.of(new Field("步骤标识", step.ident()), new Field("步骤名称", step.stepName()),
                        new Field("描述", step.description()), new Field("能力", step.capability()),
                        new Field("步骤类型", step.type()), new Field("部署状态", step.state())),
                List.of(), List.of());
    }

    static DetailOverview projectRouteDetail(MdsQueries.RouteReadModel route, int displayLimit) {
        var columns = List.of(new Column("操作号", "operationNo"), new Column("步骤标识", "stepIdent"),
                new Column("描述", "description"), new Column("Logical Recipe", "logicalRecipe"),
                new Column("EDC Plan", "edcPlan"), new Column("EDC Spec", "edcSpec"));
        var section = buildSection("路径操作与默认配置", route.operations(), displayLimit, columns,
                op -> row("operationNo", op.operationNo(), "stepIdent", op.stepIdent(), "description", op.description(),
                        "logicalRecipe", op.logicalRecipe(), "edcPlan", op.edcPlan(), "edcSpec", op.edcSpec()),
                "该路径暂无操作记录。");
        return new DetailOverview(route.ident(),
                List.of(new Field("路径标识", route.ident()), new Field("Route ID", route.routeId()),
                        new Field("版本", route.version()), new Field("描述", route.description()),
                        new Field("部署状态", route.curSetupState()),
                        new Field("操作总数", String.valueOf(route.operations().size()))),
                List.of(section), List.of());
    }

    static DetailOverview projectRecipeDetail(MdsQueries.RecipeReadModel recipe, int displayLimit) {
        var section = buildSection("配方配置设备", recipe.equipment(), displayLimit, List.of(new Column("设备标识", "eqpIdent")),
                ident -> row("eqpIdent", ident), "该配方暂无配置设备。");
        return new DetailOverview(recipe.ident(),
                List.of(new Field("机台配方标识", recipe.ident()), new Field("命名空间", recipe.namespace()),
                        new Field("Recipe ID", recipe.recipeId()), new Field("版本", recipe.version()),
                        new Field("描述", recipe.description()), new Field("部署状态", recipe.curSetupState()),
                        new Field("设备总数", String.valueOf(recipe.equipment().size()))),
                List.of(section), List.of());
    }

    static DetailOverview projectFlowDetail(MdsQueries.FlowReadModel flow, int displayLimit) {
        var columns = List.of(new Column("操作号", "operationNo"), new Column("步骤 ID", "stepId"));
        var section = buildSection("操作列表", flow.operations(), displayLimit, columns,
                op -> row("operationNo", op.operationNo(), "stepId", op.stepId()), "该流程暂无操作记录。");
        return new DetailOverview(flow.ident(),
                List.of(new Field("流程标识", flow.ident()), new Field("流程 ID", flow.processId()),
                        new Field("版本", flow.version()), new Field("流程类型", flow.procType()),
                        new Field("描述", flow.description()),
                        new Field("操作总数", String.valueOf(flow.operations().size()))),
                List.of(section), List.of());
    }

    static DetailOverview projectFlowStepOverview(MdsQueries.FlowReadModel flow,
            Map<String, MdsQueries.StepMaster> stepsByIdent, int displayLimit) {
        var joined = joinFlowSteps(flow.operations(), stepsByIdent);
        int linkedCount = (int) joined.stream().filter(FlowStepJoined::linked).count();
        var columns = List.of(new Column("操作号", "operationNo"), new Column("步骤标识", "stepIdent"),
                new Column("步骤名称", "stepName"), new Column("能力", "capability"), new Column("步骤类型", "stepType"),
                new Column("部署状态", "state"));
        var section = buildSection("流程操作与步骤总览", joined, displayLimit, columns,
                item -> row("operationNo", item.operationNo(), "stepIdent", item.stepIdent(), "stepName",
                        item.stepName(), "capability", item.capability(), "stepType", item.stepType(), "state",
                        item.state()),
                "MDS 未返回流程操作。");
        return new DetailOverview(flow.ident(),
                List.of(new Field("流程标识", flow.ident()), new Field("流程类型", flow.procType()),
                        new Field("操作总数", String.valueOf(joined.size())),
                        new Field("已关联步骤", String.valueOf(linkedCount)),
                        new Field("未关联步骤", String.valueOf(joined.size() - linkedCount))),
                List.of(section), List.of());
    }

    static DetailOverview projectCpoFlowDetail(MdsQueries.CpoFlowReadModel cpo, int displayLimit) {
        var columns = List.of(new Column("操作号", "operationNo"), new Column("Route", "routeIdent"),
                new Column("Step", "stepIdent"), new Column("类型", "stepType"), new Column("能力", "capability"),
                new Column("操作说明", "description"), new Column("Logical Recipe", "logicalRecipe"),
                new Column("EDC Plan", "edcPlan"), new Column("EDC Spec", "edcSpec"),
                new Column("Corresponding", "correspondingOperations"));
        var section = buildSection("CPO 对应操作列表", cpo.operations(), displayLimit, columns,
                op -> row("operationNo", op.operationNo(), "routeIdent", op.routeIdent(), "stepIdent", op.stepIdent(),
                        "stepType", op.stepType(), "capability", op.capability(), "description", op.description(),
                        "logicalRecipe", op.logicalRecipe(), "edcPlan", op.edcPlan(), "edcSpec", op.edcSpec(),
                        "correspondingOperations", op.correspondingOperations()),
                "MDS 未返回 CPO 对应操作。");
        return new DetailOverview(cpo.ident(),
                List.of(new Field("CPO 流程标识", cpo.ident()), new Field("流程 ID", cpo.processId()),
                        new Field("版本", cpo.version()), new Field("描述", cpo.description()),
                        new Field("对应操作总数", String.valueOf(cpo.operations().size()))),
                List.of(section), List.of());
    }

    static DetailOverview projectCpoOperationOverview(MdsQueries.CpoFlowReadModel cpo,
            Map<String, MdsQueries.StepMaster> stepsByIdent, int displayLimit) {
        var joined = joinCpoSteps(cpo.operations(), stepsByIdent);
        int linkedCount = (int) joined.stream().filter(CpoStepJoined::linked).count();
        var columns = List.of(new Column("操作号", "operationNo"), new Column("Route", "routeIdent"),
                new Column("步骤标识", "stepIdent"), new Column("步骤名称", "stepName"), new Column("能力", "capability"),
                new Column("类型", "stepType"), new Column("部署状态", "state"),
                new Column("Logical Recipe", "logicalRecipe"), new Column("EDC Plan", "edcPlan"),
                new Column("EDC Spec", "edcSpec"));
        var section = buildSection("CPO 操作配置与步骤主数据", joined, displayLimit, columns,
                item -> row("operationNo", item.operationNo(), "routeIdent", item.routeIdent(), "stepIdent",
                        item.stepIdent(), "stepName", item.stepName(), "capability", item.capability(), "stepType",
                        item.stepType(), "state", item.state(), "logicalRecipe", item.logicalRecipe(), "edcPlan",
                        item.edcPlan(), "edcSpec", item.edcSpec()),
                "MDS 未返回 CPO 对应操作。");
        return new DetailOverview(cpo.ident(),
                List.of(new Field("CPO 流程标识", cpo.ident()), new Field("对应操作总数", String.valueOf(joined.size())),
                        new Field("已关联步骤", String.valueOf(linkedCount)),
                        new Field("未关联步骤", String.valueOf(joined.size() - linkedCount))),
                List.of(section), List.of());
    }

    static DetailOverview projectChangeNoticeOverview(MdsQueries.ChangeNoticeReadModel cn,
            List<MdsQueries.ChangeNoticeContentRow> contents, int displayLimit) {
        int deployedCount = (int) contents.stream()
            .filter(item -> "Deployed".equalsIgnoreCase(item.objState()))
            .count();
        int undeployedCount = contents.size() - deployedCount;
        var columns = List.of(new Column("对象类型", "className"), new Column("对象标识", "objIdent"),
                new Column("描述", "description"), new Column("部署状态", "objState"), new Column("激活状态", "objActiveState"));
        var section = buildSection("变更单绑定对象清单", contents, displayLimit, columns,
                item -> row("className", item.className(), "objIdent", item.objIdent(), "description",
                        item.description(), "objState", item.objState(), "objActiveState", item.objActiveState()),
                "该变更单暂未绑定对象。");
        var notices = contents.isEmpty() ? List.of("该变更单当前未绑定任何建模对象。") : List.<String>of();
        return new DetailOverview(cn.ident(), List.of(new Field("变更单编号", cn.ident()), new Field("描述", cn.description()),
                new Field("部署状态", cn.curSetupState()), new Field("工作状态", cn.curWorkState()),
                new Field("责任人", cn.ownerIdent()), new Field("绑定对象总数", String.valueOf(contents.size())),
                new Field("已部署", String.valueOf(deployedCount)), new Field("未部署", String.valueOf(undeployedCount))),
                List.of(section), notices);
    }

    static DetailOverview projectRelatedReport(MdsObjectType.ResolvedObjectRef ref,
            MdsQueries.RelatedReportReadModel report, int sectionDisplayLimit) {
        var columns = List.of(new Column("视图", "scope"), new Column("对象类", "targetClass"),
                new Column("对象标识", "targetIdent"), new Column("部署状态", "curSetupState"), new Column("Active", "active"),
                new Column("Reserve", "reserve"), new Column("Obsolete", "obsolete"));
        var inUsedSection = buildSection("被谁引用（InUsed 影响面）", report.inUsedEntries(), sectionDisplayLimit, columns,
                MdsDetailProjections::relatedRow, "未发现被其他对象引用的记录。");
        var usingSection = buildSection("依赖对象（Using 上游依赖）", report.usingEntries(), sectionDisplayLimit, columns,
                MdsDetailProjections::relatedRow, "未发现上游依赖对象记录。");
        var fields = new ArrayList<Field>();
        fields.add(new Field("对象类型", ref.type().mdsClassName()));
        fields.add(new Field("查询标识", ref.rawIdent()));
        if (!ref.rawIdent().equals(ref.queryIdent())) {
            fields.add(new Field("规范化标识", ref.queryIdent()));
        }
        fields.add(new Field("当前视图-被引用数", String.valueOf(report.inUsedCount())));
        fields.add(new Field("生产视图-被引用数", String.valueOf(report.inUsedProdCount())));
        fields.add(new Field("当前视图-依赖数", String.valueOf(report.usingCount())));
        fields.add(new Field("生产视图-依赖数", String.valueOf(report.usingProdCount())));
        int totalRefs = report.inUsedCount() + report.inUsedProdCount() + report.usingCount() + report.usingProdCount();
        String statusLabel = totalRefs == 0 ? STATUS_EXISTENCE_UNVERIFIED : STATUS_REPORT_RETURNED;
        var notices = totalRefs == 0
                ? List.of("MDS 未返回该对象的关联引用记录（注：RelatedReportService 默认不校验对象是否存在，也可能表示标识不存在或无引用关系）。")
                : List.<String>of();
        return new DetailOverview(ref.queryIdent(), statusLabel, List.copyOf(fields),
                List.of(inUsedSection, usingSection), notices);
    }

    static DetailOverview projectProductDetail(MdsQueries.ProductReadModel product) {
        return new DetailOverview(product.ident(), List.of(new Field("产品标识", product.ident()),
                new Field("产品 ID", product.productId()), new Field("版本", product.version()),
                new Field("描述", product.description()), new Field("产品类型", product.productType()),
                new Field("产品阶段", product.productPhase()), new Field("产品组", product.productGroupIdent()),
                new Field("制造层", product.manufacturingLayerIdent()), new Field("默认流程", product.defaultProcessIdent()),
                new Field("光罩集", product.reticleSetIdent()), new Field("载具用途类型", product.carrierUsageTypeIdent()),
                new Field("建批方式", product.lotGenerateType()), new Field("部署状态", product.curSetupState()),
                new Field("工作状态", product.curWorkState()), new Field("关联变更单", product.changedNoticeIdent())), List.of(),
                List.of());
    }

    static DetailOverview projectProductProcessOverview(MdsQueries.ProductReadModel product,
            MdsQueries.FlowReadModel flow, Map<String, MdsQueries.StepMaster> stepsByIdent, int displayLimit) {
        var fields = new ArrayList<Field>();
        fields.add(new Field("产品标识", product.ident()));
        fields.add(new Field("产品类型", product.productType()));
        fields.add(new Field("产品组", product.productGroupIdent()));
        fields.add(new Field("默认流程", product.defaultProcessIdent()));
        fields.add(new Field("产品部署状态", product.curSetupState()));
        var notices = new ArrayList<String>();
        var columns = List.of(new Column("操作号", "operationNo"), new Column("步骤标识", "stepIdent"),
                new Column("步骤名称", "stepName"), new Column("能力", "capability"), new Column("步骤类型", "stepType"),
                new Column("部署状态", "state"));
        if (product.defaultProcessIdent().isBlank()) {
            notices.add("该产品未绑定默认流程。");
            var emptySection = new DetailSection("默认流程步骤总览", 0, columns, List.of(), "未绑定默认流程。", "");
            return new DetailOverview(product.ident(), List.copyOf(fields), List.of(emptySection),
                    List.copyOf(notices));
        }
        if (flow == null) {
            notices.add("绑定的默认流程 " + product.defaultProcessIdent() + " 未返回匹配记录。");
            var emptySection = new DetailSection("默认流程步骤总览", 0, columns, List.of(), "未找到默认流程详情。", "");
            return new DetailOverview(product.ident(), List.copyOf(fields), List.of(emptySection),
                    List.copyOf(notices));
        }
        var joined = joinFlowSteps(flow.operations(), stepsByIdent);
        int linkedCount = (int) joined.stream().filter(FlowStepJoined::linked).count();
        fields.add(new Field("流程操作总数", String.valueOf(joined.size())));
        fields.add(new Field("已关联步骤", String.valueOf(linkedCount)));
        fields.add(new Field("未关联步骤", String.valueOf(joined.size() - linkedCount)));
        var section = buildSection("默认流程步骤总览", joined, displayLimit, columns,
                item -> row("operationNo", item.operationNo(), "stepIdent", item.stepIdent(), "stepName",
                        item.stepName(), "capability", item.capability(), "stepType", item.stepType(), "state",
                        item.state()),
                "默认流程暂无操作记录。");
        return new DetailOverview(product.ident(), List.copyOf(fields), List.of(section), List.copyOf(notices));
    }

    static DetailOverview projectLogicalRecipeDetail(MdsQueries.LogicalRecipeReadModel lrcp, int displayLimit) {
        var defaultColumns = List.of(new Column("序号", "seqNo"), new Column("Machine Recipe", "rcpIdent"),
                new Column("EDC Plan", "edcPlanIdent"), new Column("EDC Spec", "edcSpecIdent"),
                new Column("说明", "description"));
        var defaultSection = buildSection("默认配方设置（Default Set）", lrcp.defaultSets(), displayLimit, defaultColumns,
                item -> row("seqNo", item.seqNo(), "rcpIdent", item.rcpIdent(), "edcPlanIdent", item.edcPlanIdent(),
                        "edcSpecIdent", item.edcSpecIdent(), "description", item.description()),
                "未配置默认配方设置。");
        var specialColumns = List.of(new Column("序号", "seqNo"), new Column("设备标识", "eqpIdent"),
                new Column("Machine Recipe", "rcpIdent"), new Column("EDC Spec", "edcSpecIdent"));
        var specialSection = buildSection("特殊机台设置（Special Set）", lrcp.specialSets(), displayLimit, specialColumns,
                item -> row("seqNo", item.seqNo(), "eqpIdent", item.eqpIdent(), "rcpIdent", item.rcpIdent(),
                        "edcSpecIdent", item.edcSpecIdent()),
                "未配置特殊机台设置。");
        return new DetailOverview(lrcp.ident(), List.of(new Field("LRCP 标识", lrcp.ident()),
                new Field("LRCP ID", lrcp.lrcpId()), new Field("版本", lrcp.version()),
                new Field("描述", lrcp.description()), new Field("解析类型", lrcp.resolutionType()),
                new Field("腔室模式", lrcp.chamberFlowMode()), new Field("工艺时间", lrcp.processTime()),
                new Field("多腔室支持",
                        lrcp.multipleChamberSupport() == null ? "" : String.valueOf(lrcp.multipleChamberSupport())),
                new Field("部署状态", lrcp.curSetupState()), new Field("关联变更单", lrcp.changedNoticeIdent())),
                List.of(defaultSection, specialSection), List.of());
    }

    static DetailOverview projectLrcpEquipmentOverview(MdsQueries.LogicalRecipeReadModel lrcp,
            List<MdsQueries.RecipeResolutionRow> resolutions, int displayLimit) {
        var counts = countResolutionStates(resolutions);
        var columns = List.of(new Column("设备标识", "eqpIdent"), new Column("Machine Recipe", "rcpIdent"),
                new Column("解析类型", "resolutionType"), new Column("优先级", "priority"),
                new Column("腔室模式", "chamberFlowMode"), new Column("PE 区域", "peAreaIdent"), new Column("部署状态", "state"));
        var section = buildSection("机台配方映射及部署状态", resolutions, displayLimit, columns,
                item -> row("eqpIdent", item.eqpIdent(), "rcpIdent", item.rcpIdent(), "resolutionType",
                        item.resolutionType(), "priority", item.priority(), "chamberFlowMode", item.chamberFlowMode(),
                        "peAreaIdent", item.peAreaIdent(), "state", item.state()),
                "未配置 Recipe Resolution 机台映射。");
        return new DetailOverview(lrcp.ident(),
                List.of(new Field("LRCP 标识", lrcp.ident()), new Field("解析类型", lrcp.resolutionType()),
                        new Field("腔室模式", lrcp.chamberFlowMode()), new Field("LRCP 部署状态", lrcp.curSetupState()),
                        new Field("映射总数", String.valueOf(resolutions.size())),
                        new Field("已部署", String.valueOf(counts.deployed())),
                        new Field("待部署", String.valueOf(counts.waitForDeploy())),
                        new Field("部署失败", String.valueOf(counts.failedToDeploy()))),
                List.of(section), List.of("本查询展示配方映射及部署状态；如需查看 LRCP 默认/特殊设置关联的 EDC Plan 与 EDC Spec，请查询 lrcp.detail。"));
    }

    static DetailOverview projectEquipmentRecipeOverview(MdsQueries.EquipmentReadModel equipment,
            List<MdsQueries.RecipeResolutionRow> resolutions, int displayLimit) {
        var counts = countResolutionStates(resolutions);
        var columns = List.of(new Column("LRCP 标识", "lrcpIdent"), new Column("Machine Recipe", "rcpIdent"),
                new Column("解析类型", "resolutionType"), new Column("优先级", "priority"), new Column("PE 区域", "peAreaIdent"),
                new Column("部署状态", "state"));
        var section = buildSection("逻辑配方与机台配方映射及部署状态", resolutions, displayLimit, columns,
                item -> row("lrcpIdent", item.lrcpIdent(), "rcpIdent", item.rcpIdent(), "resolutionType",
                        item.resolutionType(), "priority", item.priority(), "peAreaIdent", item.peAreaIdent(), "state",
                        item.state()),
                "该机台未配置 Recipe Resolution 映射。");
        return new DetailOverview(equipment.ident(),
                List.of(new Field("设备标识", equipment.ident()), new Field("所属工厂", equipment.fabIdent()),
                        new Field("设备种类", equipment.eqpKind()), new Field("设备类别", equipment.eqpCategory()),
                        new Field("设备部署状态", equipment.curSetupState()),
                        new Field("映射总数", String.valueOf(resolutions.size())),
                        new Field("已部署", String.valueOf(counts.deployed())),
                        new Field("待部署", String.valueOf(counts.waitForDeploy())),
                        new Field("部署失败", String.valueOf(counts.failedToDeploy()))),
                List.of(section), List.of("本查询展示配方映射及部署状态，包含已部署、待部署及部署失败记录。"));
    }

    private static ResolutionStateCounts countResolutionStates(List<MdsQueries.RecipeResolutionRow> rows) {
        int deployed = 0;
        int wait = 0;
        int failed = 0;
        for (var row : rows) {
            if ("Deployed".equalsIgnoreCase(row.state())) {
                deployed++;
            }
            else if ("WaitForDeploy".equalsIgnoreCase(row.state())) {
                wait++;
            }
            else if ("FailToDeploy".equalsIgnoreCase(row.state()) || "FailedToDeploy".equalsIgnoreCase(row.state())) {
                failed++;
            }
        }
        return new ResolutionStateCounts(deployed, wait, failed);
    }

    private record ResolutionStateCounts(int deployed, int waitForDeploy, int failedToDeploy) {

    }

    static DetailOverview projectEdcPlanDetail(MdsQueries.EdcPlanReadModel plan, int displayLimit) {
        var columns = List.of(new Column("序号", "seqNo"), new Column("量测项", "edcItemName"),
                new Column("项类型", "itemType"), new Column("量测类型", "measureType"), new Column("数据类型", "dataType"),
                new Column("单位", "unit"), new Column("公式标识", "formulaIdent"), new Column("计算表达式", "calcExpression"),
                new Column("采集模式", "edcMode"));
        var section = buildSection("量测数据项（Data Items）", plan.dataItems(), displayLimit, columns,
                item -> row("seqNo", item.seqNo(), "edcItemName", item.edcItemName(), "itemType", item.itemType(),
                        "measureType", item.measureType(), "dataType", item.dataType(), "unit", item.unit(),
                        "formulaIdent", item.formulaIdent(), "calcExpression", item.calcExpression(), "edcMode",
                        item.edcMode()),
                "该 EDC Plan 暂无量测数据项。");
        return new DetailOverview(plan.ident(),
                List.of(new Field("EDC Plan 标识", plan.ident()), new Field("计划 ID", plan.edcPlanId()),
                        new Field("EDC 类型", plan.edcType()), new Field("采集用途", plan.collectionUseType()),
                        new Field("前置 EDC Plan", plan.preEdcPlanIdent()), new Field("所属工厂", plan.fabIdent()),
                        new Field("部门", plan.departmentIdent()), new Field("部署状态", plan.curSetupState()),
                        new Field("关联变更单", plan.changedNoticeIdent()),
                        new Field("量测项总数", String.valueOf(plan.dataItems().size()))),
                List.of(section), List.of());
    }

    static DetailOverview projectEdcSpecDetail(MdsQueries.EdcSpecReadModel spec, int displayLimit) {
        var columns = List.of(new Column("序号", "seqNo"), new Column("量测项", "edcItemName"),
                new Column("Chart ID", "chartId"), new Column("目标值", "targetValue"),
                new Column("Spec 下限", "specLowerLimit"), new Column("Spec 上限", "specUpperLimit"),
                new Column("Control 下限", "controlLowerLimit"), new Column("Control 上限", "controlUpperLimit"),
                new Column("Screen 下限", "screenLowerLimit"), new Column("Screen 上限", "screenUpperLimit"));
        var section = buildSection("规格上下限项（Spec Items）", spec.specItems(), displayLimit, columns,
                item -> row("seqNo", item.seqNo(), "edcItemName", item.edcItemName(), "chartId", item.chartId(),
                        "targetValue", item.targetValue(), "specLowerLimit", item.specLowerLimit(), "specUpperLimit",
                        item.specUpperLimit(), "controlLowerLimit", item.controlLowerLimit(), "controlUpperLimit",
                        item.controlUpperLimit(), "screenLowerLimit", item.screenLowerLimit(), "screenUpperLimit",
                        item.screenUpperLimit()),
                "该 EDC Spec 暂无规格项。");
        return new DetailOverview(spec.ident(),
                List.of(new Field("EDC Spec 标识", spec.ident()), new Field("规格 ID", spec.edcSpecId()),
                        new Field("采集用途", spec.collectionUseType()), new Field("OCAP 流程", spec.ocapFlowId()),
                        new Field("部署状态", spec.curSetupState()), new Field("关联变更单", spec.changedNoticeIdent()),
                        new Field("规格项总数", String.valueOf(spec.specItems().size()))),
                List.of(section), List.of());
    }

    static DetailOverview projectFormulaDetail(MdsQueries.FormulaReadModel formula) {
        return new DetailOverview(formula.ident(),
                List.of(new Field("公式标识", formula.ident()), new Field("公式 ID", formula.formulaId()),
                        new Field("输入类型", formula.inputType()), new Field("输出类型", formula.outputType()),
                        new Field("公式表达式", formula.expression()), new Field("描述", formula.description()),
                        new Field("部署状态", formula.curSetupState())),
                List.of(), List.of());
    }

    /**
     * 纯函数关联 EDC Plan 完整量测项与批量查询到的 Formula，严格区分完整领域计数与最终展示截断。
     */
    static EdcPlanFormulaAssociation associateEdcPlanFormulas(MdsQueries.EdcPlanReadModel plan,
            List<String> allReferencedIdents, List<String> queriedIdents,
            Map<String, MdsQueries.FormulaReadModel> formulasByIdent) {
        int referencedCount = allReferencedIdents.size();
        int queriedCount = queriedIdents.size();
        int skippedCount = Math.max(referencedCount - queriedCount, 0);
        int linkedFormulaCount = (int) queriedIdents.stream().filter(formulasByIdent::containsKey).count();
        int missingFormulaCount = Math.max(queriedCount - linkedFormulaCount, 0);
        var rows = plan.dataItems().stream().map(item -> {
            var formula = item.formulaIdent().isBlank() ? null : formulasByIdent.get(item.formulaIdent());
            return new EdcPlanFormulaJoined(item.seqNo(), item.edcItemName(), item.unit(), item.formulaIdent(),
                    formula == null ? "" : formula.inputType(), formula == null ? "" : formula.outputType(),
                    formula == null ? "" : formula.expression(), formula == null ? "" : formula.curSetupState());
        }).toList();
        return new EdcPlanFormulaAssociation(plan.dataItems().size(), referencedCount, queriedCount, linkedFormulaCount,
                missingFormulaCount, skippedCount, rows);
    }

    static DetailOverview projectEdcPlanFormulaOverview(MdsQueries.EdcPlanReadModel plan,
            EdcPlanFormulaAssociation association, int displayLimit) {
        var columns = List.of(new Column("序号", "seqNo"), new Column("量测项", "edcItemName"), new Column("单位", "unit"),
                new Column("公式标识", "formulaIdent"), new Column("输入类型", "inputType"), new Column("输出类型", "outputType"),
                new Column("公式表达式", "expression"), new Column("公式状态", "formulaState"));
        var section = buildSection("量测项与计算公式关联", association.rows(), displayLimit, columns,
                item -> row("seqNo", item.seqNo(), "edcItemName", item.edcItemName(), "unit", item.unit(),
                        "formulaIdent", item.formulaIdent(), "inputType", item.inputType(), "outputType",
                        item.outputType(), "expression", item.expression(), "formulaState", item.formulaState()),
                "该 EDC Plan 暂无量测数据项。");
        var notices = new ArrayList<String>();
        if (association.skippedFormulaCount() > 0) {
            notices.add("该计划引用了 " + association.referencedFormulaCount() + " 个不同公式，本次仅查询前 "
                    + association.queriedFormulaCount() + " 个，另有 " + association.skippedFormulaCount()
                    + " 个公式因超出单次上限未查询。");
        }
        if (association.missingFormulaCount() > 0) {
            notices.add("有 " + association.missingFormulaCount() + " 个已查询公式未找到或当前账号无权限查看，对应字段已留空。");
        }
        return new DetailOverview(plan.ident(),
                List.of(new Field("EDC Plan 标识", plan.ident()), new Field("EDC 类型", plan.edcType()),
                        new Field("部署状态", plan.curSetupState()),
                        new Field("量测项总数", String.valueOf(association.totalDataItems())),
                        new Field("引用不同公式数", String.valueOf(association.referencedFormulaCount())),
                        new Field("已查询公式数", String.valueOf(association.queriedFormulaCount())),
                        new Field("已关联公式数", String.valueOf(association.linkedFormulaCount())),
                        new Field("未返回公式数", String.valueOf(association.missingFormulaCount())),
                        new Field("超限未查公式数", String.valueOf(association.skippedFormulaCount()))),
                List.of(section), List.copyOf(notices));
    }

    record EdcPlanFormulaJoined(Integer seqNo, String edcItemName, String unit, String formulaIdent, String inputType,
            String outputType, String expression, String formulaState) {

    }

    record EdcPlanFormulaAssociation(int totalDataItems, int referencedFormulaCount, int queriedFormulaCount,
            int linkedFormulaCount, int missingFormulaCount, int skippedFormulaCount, List<EdcPlanFormulaJoined> rows) {

    }

    static List<FlowStepJoined> joinFlowSteps(List<MdsQueries.FlowOperation> operations,
            Map<String, MdsQueries.StepMaster> stepsByIdent) {
        return operations.stream().map(op -> {
            var step = stepsByIdent.get(op.stepId());
            return new FlowStepJoined(op.operationNo(), op.stepId(), step == null ? "" : step.stepName(),
                    step == null ? "" : step.capability(), step == null ? "" : step.type(),
                    step == null ? "" : step.state(), step != null);
        }).toList();
    }

    static List<CpoStepJoined> joinCpoSteps(List<MdsQueries.CpoOperation> operations,
            Map<String, MdsQueries.StepMaster> stepsByIdent) {
        return operations.stream().map(op -> {
            var step = stepsByIdent.get(op.stepIdent());
            return new CpoStepJoined(op.operationNo(), op.routeIdent(), op.stepIdent(),
                    step == null ? "" : step.stepName(), step == null ? op.capability() : step.capability(),
                    step == null ? op.stepType() : step.type(), step == null ? "" : step.state(), op.logicalRecipe(),
                    op.edcPlan(), op.edcSpec(), step != null);
        }).toList();
    }

    static DetailOverview withReferencedDetails(DetailOverview base, List<ReferencedDetail> objects, String countLabel,
            String parentLabel) {
        var fields = new ArrayList<>(base.fields());
        fields.add(new Field(countLabel, String.valueOf(objects.size())));
        fields
            .add(new Field("未找到关联对象数", String.valueOf(objects.stream().filter(item -> item.detail() == null).count())));
        var sections = new ArrayList<>(base.sections());
        var notices = new ArrayList<>(base.notices());
        objects.forEach(item -> appendReferencedDetail(item, sections, notices, parentLabel));
        return new DetailOverview(base.ident(), fields, sections, notices);
    }

    private static void appendReferencedDetail(ReferencedDetail object, List<DetailSection> sections,
            List<String> notices, String parentLabel) {
        String label = object.label();
        if (object.detail() == null) {
            notices.add("未找到关联对象 " + label + "；保留 " + parentLabel + " 原始引用，不推断关联数据。");
            return;
        }
        var detail = object.detail();
        sections.add(buildSection(label + " · 主数据", detail.fields(), DEFAULT_SECTION_DISPLAY_LIMIT,
                List.of(new Column("字段", "label"), new Column("值", "value")),
                field -> row("label", field.label(), "value", field.value()), "未返回主数据字段。"));
        detail.sections()
            .forEach(section -> sections.add(new DetailSection(label + " · " + section.title(), section.totalCount(),
                    section.columns(), section.rows(), section.emptyText(), section.truncationNote())));
    }

    static <T> DetailSection buildSection(String title, List<T> items, int displayLimit, List<Column> columns,
            Function<T, Map<String, Object>> rowMapper, String emptyText) {
        int safeLimit = Math.max(1, displayLimit);
        int totalCount = items.size();
        var projected = items.stream().limit(safeLimit).map(rowMapper).toList();
        String truncationNote = totalCount > projected.size()
                ? "页面展示前 " + projected.size() + " 条，完整数量为 " + totalCount + " 条。" : "";
        return new DetailSection(title, totalCount, columns, projected, emptyText, truncationNote);
    }

    private static Map<String, Object> relatedRow(MdsQueries.RelatedEntry entry) {
        return row("scope", entry.scope(), "targetClass", entry.targetClass(), "targetIdent", entry.targetIdent(),
                "curSetupState", entry.curSetupState(), "active", entry.active(), "reserve", entry.reserve(),
                "obsolete", entry.obsolete());
    }

    static Map<String, Object> row(Object... keyValues) {
        if (keyValues.length % 2 != 0) {
            throw new IllegalArgumentException("keyValues must have even length");
        }
        var map = new LinkedHashMap<String, Object>();
        for (int i = 0; i < keyValues.length; i += 2) {
            map.put(String.valueOf(keyValues[i]), keyValues[i + 1]);
        }
        return map;
    }

    record Field(String label, String value) {

    }

    record Column(String label, String key) {

    }

    record DetailSection(String title, int totalCount, List<Column> columns, List<Map<String, Object>> rows,
            String emptyText, String truncationNote) {

        DetailSection {
            Objects.requireNonNull(title, "title");
            columns = List.copyOf(Objects.requireNonNull(columns, "columns"));
            rows = List.copyOf(Objects.requireNonNull(rows, "rows"));
            emptyText = emptyText == null ? "" : emptyText;
            truncationNote = truncationNote == null ? "" : truncationNote;
        }

    }

    record ReferencedDetail(String label, DetailOverview detail) {
    }

    record DetailOverview(String ident, String statusLabel, List<Field> fields, List<DetailSection> sections,
            List<String> notices) {

        DetailOverview(String ident, List<Field> fields, List<DetailSection> sections, List<String> notices) {
            this(ident, STATUS_FOUND, fields, sections, notices);
        }

        DetailOverview {
            Objects.requireNonNull(ident, "ident");
            statusLabel = (statusLabel == null || statusLabel.isBlank()) ? STATUS_FOUND : statusLabel;
            fields = List.copyOf(Objects.requireNonNull(fields, "fields"));
            sections = List.copyOf(Objects.requireNonNull(sections, "sections"));
            notices = List.copyOf(Objects.requireNonNull(notices, "notices"));
        }

    }

    record FlowStepJoined(String operationNo, String stepIdent, String stepName, String capability, String stepType,
            String state, boolean linked) {

    }

    record CpoStepJoined(String operationNo, String routeIdent, String stepIdent, String stepName, String capability,
            String stepType, String state, String logicalRecipe, String edcPlan, String edcSpec, boolean linked) {

    }

}
