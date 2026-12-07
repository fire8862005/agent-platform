package quick.start.boot.mdsassistant;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import quick.start.boot.agentplatform.core.AgentQueryResult;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class MdsBusinessQueryTest {

    private final MdsQueries queries = mock(MdsQueries.class);

    private final AtomicInteger issued = new AtomicInteger();

    @Test
    void informalQuestionUsesAValidatedPlanAndActualVersionData() {
        when(queries.flowVersions("current-user", "P1")).thenReturn(
                new AgentQueryResult<>(2, List.of(), MdsQueries.SOURCE, "flow.versions", "table"));
        var business = new MdsBusinessQuery(queries, (catalog, message, turns) -> {
            assertThat(catalog).contains("flow.versions");
            assertThat(catalog).contains("ident (required)");
            assertThat(catalog).contains("routing hints: 查询某流程有哪些版本");
            assertThat(message).isEqualTo("P1 以前还有哪些版本？");
            return ProposalFixtures.targeted("flow.versions", Map.of("ident", "P1"));
        });
        var result = business.run("P1 以前还有哪些版本？", this::credential, List.of(), null, allowedCapability -> { });
        assertThat(result.data().total()).isEqualTo(2);
        assertThat(result.answer()).contains("P1", "2");
        assertThat(issued).hasValue(1);
    }

    @Test
    void askingForCombinedCapabilitiesReturnsTheRegisteredCatalogWithoutQueryingMds() {
        var business = new MdsBusinessQuery(queries, (catalog, message, turns) -> {
            assertThat(catalog).contains("assistant.capabilities");
            assertThat(catalog).contains("routing hints: 了解助手的能力范围、可查询业务范围和跨接口组合场景");
            assertThat(message).isEqualTo("有什么组合能力可以查询的");
            return new MdsBusinessQuery.Proposal(MdsBusinessQuery.Intent.CAPABILITY_DISCOVERY, "assistant.capabilities",
                    Map.of(), MdsBusinessQuery.Scope.NONE, null, null);
        });

        var reply = business.run("有什么组合能力可以查询的", this::credential, List.of(), null, allowedCapability -> {
        });

        assertThat(reply.data().total()).isEqualTo(41);
        var combined = reply.data()
            .rows()
            .stream()
            .map(MdsBusinessQuery.SupportedCapability.class::cast)
            .filter(capability -> "flow.step.overview".equals(capability.capability()))
            .findFirst()
            .orElseThrow();
        assertThat(combined.kind()).isEqualTo("跨接口组合");
        assertThat(combined.parameters()).contains("ident（必填）", "完整流程标识");
        assertThat(combined.examples()).contains("查询流程有哪些步骤");
        assertThat(reply.answer()).contains("跨接口组合查询").contains("flow.step.overview");
        assertThat(reply.answer()).contains("cpo.operation.overview");
        assertThat(issued).hasValue(0);
        verifyNoInteractions(queries);
    }

    @Test
    void askingWhatCombinedCapabilitiesTheAssistantHasRoutesToTheCatalog() {
        var business = new MdsBusinessQuery(queries, (catalog, message, turns) -> {
            assertThat(catalog).contains("助手的能力范围", "可查询业务范围", "跨接口组合场景");
            assertThat(message).isEqualTo("你有什么组合能力");
            return new MdsBusinessQuery.Proposal(MdsBusinessQuery.Intent.CAPABILITY_DISCOVERY, "assistant.capabilities",
                    Map.of(), MdsBusinessQuery.Scope.NONE, null, null);
        });

        var reply = business.run("你有什么组合能力", this::credential, List.of(), null, allowedCapability -> {
        });

        assertThat(reply.data().capability()).isEqualTo("assistant.capabilities");
        assertThat(reply.answer()).contains("跨接口组合查询").contains("cpo.operation.overview");
        assertThat(issued).hasValue(0);
        verifyNoInteractions(queries);
    }

    @Test
    void capabilityDiscoveryUsesPlannerRoutingAcrossDifferentNaturalPhrasings() {
        var messages = List.of("你能查哪些生产信息？", "流程和步骤能不能一起查？", "目前助手能做哪些跨场景查询？");
        var business = new MdsBusinessQuery(queries, (catalog, message, turns) -> {
            assertThat(catalog).contains("助手的能力范围", "可查询业务范围", "跨接口组合场景");
            assertThat(messages).contains(message);
            return new MdsBusinessQuery.Proposal(MdsBusinessQuery.Intent.CAPABILITY_DISCOVERY, "assistant.capabilities",
                    Map.of(), MdsBusinessQuery.Scope.NONE, null, null);
        });

        for (var message : messages) {
            var reply = business.run(message, this::credential, List.of(), null, allowedCapability -> {
            });
            assertThat(reply.data().capability()).isEqualTo("assistant.capabilities");
        }

        assertThat(issued).hasValue(0);
        verifyNoInteractions(queries);
    }

    @Test
    void deploymentResponseUsesTheBusinessStatusReturnedByMds() {
        when(queries.flowDeployment("current-user", "P1.0")).thenReturn(
                new AgentQueryResult<>(1, List.of(new MdsQueries.Flow("P1.0", "Main", "WaitForDeploy")),
                        MdsQueries.SOURCE, "flow.deployment", "table"));
        var business = new MdsBusinessQuery(queries,
                (catalog, message, turns) -> ProposalFixtures.targeted("flow.deployment", Map.of("ident", "P1.0")));
        assertThat(business.run("P1.0 已经部署了吗？", this::credential, List.of(), null, allowedCapability -> { }).answer()).contains("P1.0", "待部署");
    }

    @Test
    void anUnsupportedPlannerProposalReportsTheSupportedScope() {
        var business = new MdsBusinessQuery(queries, (catalog, message, turns) -> ProposalFixtures.unsupported());
        assertThatThrownBy(() -> business.run("看看设备现在的运行状态", this::credential, List.of(), null, allowedCapability -> {
        })).isInstanceOf(MdsBusinessQuery.Notice.class).hasMessageContaining("最新版流程");
        assertThat(issued).hasValue(0);
    }

    @Test
    void plannerCannotPassAnEquipmentFilterThatTheListQueryIgnores() {
        var business = new MdsBusinessQuery(queries,
                (catalog, message, turns) -> ProposalFixtures.targeted("equipment.list", Map.of("ident", "EQP01")));

        assertThatThrownBy(() -> business.run("查询设备列表 EQP01", this::credential, List.of(), null, allowedCapability -> {
        })).isInstanceOf(MdsBusinessQuery.Notice.class);
        assertThat(issued).hasValue(0);
        verifyNoInteractions(queries);
    }

    @Test
    void plannerCanRouteACombinedFlowAndStepQuestion() {
        when(queries.flowStepOverview("current-user", "B08DDFOXDWOXB.0")).thenReturn(
                MdsQueries.singleDetail(
                        new MdsDetailProjections.DetailOverview("B08DDFOXDWOXB.0", List.of(), List.of(), List.of()),
                        "flow-detail + step-master", "flow.step.overview"));
        var business = new MdsBusinessQuery(queries,
                (catalog, message, turns) -> ProposalFixtures.targeted("flow.step.overview", Map.of("ident", "B08DDFOXDWOXB.0")));

        var result = business.run("B08DDFOXDWOXB.0 有哪些步骤，每个步骤的能力和部署状态是什么？", this::credential, List.of(), null, allowedCapability -> { });

        assertThat(result.data().capability()).isEqualTo("flow.step.overview");
        assertThat(result.answer()).contains("步骤").contains("B08DDFOXDWOXB.0");
        assertThat(issued).hasValue(1);
    }

    @Test
    void plannerCanRouteCpoDetailsAndCombinedCpoStepQuestions() {
        when(queries.cpoFlowDetail("current-user", "P1.0")).thenReturn(MdsQueries.singleDetail(
                new MdsDetailProjections.DetailOverview("P1.0", List.of(),
                        List.of(new MdsDetailProjections.DetailSection("CPO 对应操作列表", 1, List.of(), List.of(), "", "")),
                        List.of()),
                "/utility/cpo-flow/searchDetail", MdsCapabilityCatalog.CPO_FLOW_DETAIL));
        when(queries.cpoOperationOverview("current-user", "P1.0")).thenReturn(MdsQueries.singleDetail(
                new MdsDetailProjections.DetailOverview("P1.0", List.of(), List.of(), List.of()),
                "cpo-detail + step-master", MdsCapabilityCatalog.CPO_OPERATION_OVERVIEW));
        var business = new MdsBusinessQuery(queries, (catalog, message, turns) -> message.contains("route")
                ? ProposalFixtures.targeted(MdsCapabilityCatalog.CPO_FLOW_DETAIL, Map.of("ident", "P1.0"))
                : ProposalFixtures.targeted(MdsCapabilityCatalog.CPO_OPERATION_OVERVIEW, Map.of("ident", "P1.0")));

        var detail = business.run("查询 CPO route 配置 P1.0", this::credential, List.of(), null, allowedCapability -> { });
        var overview = business.run("查看 CPO 每个操作对应的步骤能力和状态 P1.0", this::credential, List.of(), null, allowedCapability -> { });

        assertThat(detail.answer()).contains("CPO", "1");
        assertThat(detail.data().capability()).isEqualTo(MdsCapabilityCatalog.CPO_FLOW_DETAIL);
        assertThat(overview.answer()).contains("步骤主数据");
        assertThat(overview.data().capability()).isEqualTo(MdsCapabilityCatalog.CPO_OPERATION_OVERVIEW);
        assertThat(issued).hasValue(2);
    }

    @Test
    void plannerArgumentsArePassedToTheCatalogAndShownAsTheQueryCriterion() {
        when(queries.flowVersions("current-user", "P1")).thenReturn(
                new AgentQueryResult<>(1, List.of(), MdsQueries.SOURCE, "flow.versions", "table"));
        var business = new MdsBusinessQuery(queries, (catalog, message, turns) ->
                ProposalFixtures.targeted("flow.versions", Map.of("ident", "P1")));

        var reply = business.run("查询流程历史版本 P1", this::credential, List.of(), null, allowedCapability -> { });

        assertThat(reply.criterion()).isEqualTo("P1");
        assertThat(reply.data().capability()).isEqualTo("flow.versions");
        assertThat(issued).hasValue(1);
    }

    @Test
    void phase1To3ExpandedCapabilitiesRouteAndSummarizeCleanly() {
        when(queries.changeNoticeOverview("current-user", "CN-2026-001")).thenReturn(MdsQueries.singleDetail(
                new MdsDetailProjections.DetailOverview("CN-2026-001", List.of(),
                        List.of(new MdsDetailProjections.DetailSection("变更内容明细", 2, List.of(), List.of(), "", ""),
                                new MdsDetailProjections.DetailSection("签核历史", 1, List.of(), List.of(), "", "")),
                        List.of()),
                "/utility/change-notice/searchList", MdsCapabilityCatalog.CN_OVERVIEW));
        when(queries.productMaster("current-user", "PROD_A.0")).thenReturn(MdsQueries.singleDetail(
                new MdsDetailProjections.DetailOverview("PROD_A.0", List.of(), List.of(), List.of()),
                "/api/PR03/SvcGetObjectInfo", MdsCapabilityCatalog.PRODUCT_MASTER));
        when(queries.productProcessOverview("current-user", "PROD_A.0")).thenReturn(MdsQueries.singleDetail(
                new MdsDetailProjections.DetailOverview("PROD_A.0", List.of(),
                        List.of(new MdsDetailProjections.DetailSection("默认流程操作与步骤主数据", 3, List.of(), List.of(), "", "")),
                        List.of()),
                "product + flow + step", MdsCapabilityCatalog.PRODUCT_PROCESS_OVERVIEW));
        when(queries.lrcpDetail("current-user", "LRCP_A")).thenReturn(MdsQueries.singleDetail(
                new MdsDetailProjections.DetailOverview("LRCP_A", List.of(),
                        List.of(new MdsDetailProjections.DetailSection("默认配方集合", 1, List.of(), List.of(), "", ""),
                                new MdsDetailProjections.DetailSection("特殊设备配方集合", 1, List.of(), List.of(), "", "")),
                        List.of()),
                "/api/EQ10/SvcGetObjectInfo", MdsCapabilityCatalog.LRCP_DETAIL));
        when(queries.lrcpEquipmentOverview("current-user", "LRCP_A")).thenReturn(MdsQueries.singleDetail(
                new MdsDetailProjections.DetailOverview("LRCP_A", List.of(),
                        List.of(new MdsDetailProjections.DetailSection("设备配方映射清单", 2, List.of(), List.of(), "", "")),
                        List.of()),
                "lrcp + resolution", MdsCapabilityCatalog.LRCP_EQUIPMENT_OVERVIEW));
        when(queries.equipmentRecipeOverview("current-user", "EQP01")).thenReturn(MdsQueries.singleDetail(
                new MdsDetailProjections.DetailOverview("EQP01", List.of(),
                        List.of(new MdsDetailProjections.DetailSection("设备配方映射清单", 4, List.of(), List.of(), "", "")),
                        List.of()),
                "equipment + resolution", MdsCapabilityCatalog.EQUIPMENT_RECIPE_OVERVIEW));
        when(queries.edcPlanDetail("current-user", "PLAN_1")).thenReturn(MdsQueries.singleDetail(
                new MdsDetailProjections.DetailOverview("PLAN_1", List.of(),
                        List.of(new MdsDetailProjections.DetailSection("量测项明细", 5, List.of(), List.of(), "", "")),
                        List.of()),
                "/api/EQ12/SvcGetObjectInfo", MdsCapabilityCatalog.EDC_PLAN_DETAIL));
        when(queries.edcSpecDetail("current-user", "SPEC_1")).thenReturn(MdsQueries.singleDetail(
                new MdsDetailProjections.DetailOverview("SPEC_1", List.of(),
                        List.of(new MdsDetailProjections.DetailSection("规格限制明细", 2, List.of(), List.of(), "", "")),
                        List.of()),
                "/api/EQ13/SvcGetObjectInfo", MdsCapabilityCatalog.EDC_SPEC_DETAIL));
        when(queries.edcFormulaDetail("current-user", "F_1")).thenReturn(MdsQueries.singleDetail(
                new MdsDetailProjections.DetailOverview("F_1", List.of(), List.of(), List.of()),
                "/api/EQ14/SvcGetObjectInfo", MdsCapabilityCatalog.EDC_FORMULA_DETAIL));
        when(queries.edcPlanFormulaOverview("current-user", "PLAN_1")).thenReturn(MdsQueries.singleDetail(
                new MdsDetailProjections.DetailOverview("PLAN_1", List.of(),
                        List.of(new MdsDetailProjections.DetailSection("量测项与计算公式对照", 5, List.of(), List.of(), "", "")),
                        List.of()),
                "edc-plan + formula", MdsCapabilityCatalog.EDC_PLAN_FORMULA_OVERVIEW));

        var cases = List.of(
                new Object[] { "查看变更单 CN-2026-001", MdsCapabilityCatalog.CN_OVERVIEW, "CN-2026-001", "2 个绑定对象" },
                new Object[] { "查询产品 PROD_A.0 主数据", MdsCapabilityCatalog.PRODUCT_MASTER, "PROD_A.0", "PROD_A.0" },
                new Object[] { "查产品 PROD_A.0 的默认流程和步骤", MdsCapabilityCatalog.PRODUCT_PROCESS_OVERVIEW, "PROD_A.0", "默认流程与步骤总览" },
                new Object[] { "查看逻辑配方 LRCP_A", MdsCapabilityCatalog.LRCP_DETAIL, "LRCP_A", "逻辑配方 LRCP_A" },
                new Object[] { "LRCP_A 下发到了哪些设备", MdsCapabilityCatalog.LRCP_EQUIPMENT_OVERVIEW, "LRCP_A", "2 条机台配方映射" },
                new Object[] { "设备 EQP01 下发了哪些配方", MdsCapabilityCatalog.EQUIPMENT_RECIPE_OVERVIEW, "EQP01", "4 条配方映射" },
                new Object[] { "查量测计划 PLAN_1", MdsCapabilityCatalog.EDC_PLAN_DETAIL, "PLAN_1", "5 个量测项" },
                new Object[] { "查量测规格 SPEC_1", MdsCapabilityCatalog.EDC_SPEC_DETAIL, "SPEC_1", "2 个规格项" },
                new Object[] { "查计算公式 F_1", MdsCapabilityCatalog.EDC_FORMULA_DETAIL, "F_1", "计算公式 F_1" },
                new Object[] { "查量测计划 PLAN_1 关联了哪些计算公式", MdsCapabilityCatalog.EDC_PLAN_FORMULA_OVERVIEW, "PLAN_1", "量测项与计算公式关联" });

        for (var c : cases) {
            String message = (String) c[0];
            String capability = (String) c[1];
            String ident = (String) c[2];
            String expectedSnippet = (String) c[3];
            var business = new MdsBusinessQuery(queries,
                    (catalog, q, turns) -> ProposalFixtures.targeted(capability, Map.of("ident", ident)));
            var reply = business.run(message, this::credential, List.of(), null, allowedCapability -> { });
            assertThat(reply.data().capability()).isEqualTo(capability);
            assertThat(reply.answer()).contains(expectedSnippet);
        }
        assertThat(issued).hasValue(10);
    }

    @Test
    void i04CatalogDescriptionsOmitConcreteExampleIdentsAndSeparateFlowDetailFromStepOverview() {
        var metadata = MdsCapabilityCatalog.assemble(queries).metadata();
        String description = new quick.start.boot.agentplatform.core.CapabilityPromptRenderer()
            .renderFull(metadata.descriptions())
            .promptText();
        assertThat(description).doesNotContain("ACME_MESA_EQP01", "PROD_A.0", "B08DDFOXDWOXB", "CN_2026_001",
                "ACME_NOR_MEAS02.0");
        assertThat(description).contains("机台配方", "recipe");
        var flowDetailDesc = metadata.descriptions()
            .stream()
            .filter(d -> MdsCapabilityCatalog.FLOW_DETAIL.equals(d.id()))
            .findFirst()
            .orElseThrow();
        assertThat(flowDetailDesc.description()).doesNotContain("步骤列表");
    }

    @Test
    void businessQueryRuntimeHoldsNoRawCatalogOrHandlerAndExcludesAssistantCapabilitiesFromCatalog() {
        var metadata = MdsCapabilityCatalog.assemble(queries).metadata();
        assertThat(metadata.descriptions()).hasSize(41);
        assertThat(metadata.capabilityIds()).doesNotContain("equipment.list");
        assertThat(metadata.descriptions())
            .extracting(quick.start.boot.agentplatform.core.BusinessQueryCatalog.CapabilityDescription::id)
            .doesNotContain("assistant.capabilities");

        for (var field : MdsBusinessQuery.class.getDeclaredFields()) {
            assertThat(field.getType())
                .as("MdsBusinessQuery field %s must not retain raw catalog or capability", field.getName())
                .isNotEqualTo(quick.start.boot.agentplatform.core.BusinessQueryCatalog.class)
                .isNotEqualTo(quick.start.boot.agentplatform.core.BusinessQueryCatalog.Capability.class)
                .isNotEqualTo(MdsCapabilityCatalog.Assembly.class);
        }
        for (var field : MdsCapabilityCatalog.Metadata.class.getDeclaredFields()) {
            assertThat(field.getType())
                .as("MdsCapabilityCatalog.Metadata field %s must not retain raw catalog", field.getName())
                .isNotEqualTo(quick.start.boot.agentplatform.core.BusinessQueryCatalog.class);
        }
        for (var field : MdsCapabilityCatalog.CapabilityMeta.class.getDeclaredFields()) {
            assertThat(field.getType())
                .as("MdsCapabilityCatalog.CapabilityMeta field %s must not retain raw Capability", field.getName())
                .isNotEqualTo(quick.start.boot.agentplatform.core.BusinessQueryCatalog.Capability.class);
        }
    }

    private String credential() {
        issued.incrementAndGet();
        return "current-user";
    }

}
