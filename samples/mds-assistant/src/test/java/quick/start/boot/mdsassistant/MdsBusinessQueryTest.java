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
        var business = new MdsBusinessQuery(queries, (catalog, message) -> {
            assertThat(catalog).contains("flow.versions");
            assertThat(catalog).contains("ident (required)");
            assertThat(catalog).contains("routing hints: 查询某流程有哪些版本");
            assertThat(message).isEqualTo("P1 以前还有哪些版本？");
            return new MdsBusinessQuery.Proposal("flow.versions", Map.of("ident", "P1"));
        });
        var result = business.run("P1 以前还有哪些版本？", this::credential);
        assertThat(result.data().total()).isEqualTo(2);
        assertThat(result.answer()).contains("P1", "2");
        assertThat(issued).hasValue(1);
    }

    @Test
    void askingForCombinedCapabilitiesReturnsTheRegisteredCatalogWithoutQueryingMds() {
        var business = new MdsBusinessQuery(queries, (catalog, message) -> {
            assertThat(catalog).contains("assistant.capabilities");
            assertThat(catalog).contains("routing hints: 了解助手的能力范围、可查询业务范围和跨接口组合场景");
            assertThat(message).isEqualTo("有什么组合能力可以查询的");
            return new MdsBusinessQuery.Proposal(MdsBusinessQuery.Intent.CAPABILITY_DISCOVERY, "assistant.capabilities",
                    Map.of());
        });

        var reply = business.run("有什么组合能力可以查询的", this::credential);

        assertThat(reply.data().total()).isEqualTo(10);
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
        var business = new MdsBusinessQuery(queries, (catalog, message) -> {
            assertThat(catalog).contains("助手的能力范围", "可查询业务范围", "跨接口组合场景");
            assertThat(message).isEqualTo("你有什么组合能力");
            return new MdsBusinessQuery.Proposal(MdsBusinessQuery.Intent.CAPABILITY_DISCOVERY, "assistant.capabilities",
                    Map.of());
        });

        var reply = business.run("你有什么组合能力", this::credential);

        assertThat(reply.data().capability()).isEqualTo("assistant.capabilities");
        assertThat(reply.answer()).contains("跨接口组合查询").contains("cpo.operation.overview");
        assertThat(issued).hasValue(0);
        verifyNoInteractions(queries);
    }

    @Test
    void capabilityDiscoveryUsesPlannerRoutingAcrossDifferentNaturalPhrasings() {
        var messages = List.of("你能查哪些生产信息？", "流程和步骤能不能一起查？", "目前助手能做哪些跨场景查询？");
        var business = new MdsBusinessQuery(queries, (catalog, message) -> {
            assertThat(catalog).contains("助手的能力范围", "可查询业务范围", "跨接口组合场景");
            assertThat(messages).contains(message);
            return new MdsBusinessQuery.Proposal(MdsBusinessQuery.Intent.CAPABILITY_DISCOVERY, "assistant.capabilities",
                    Map.of());
        });

        for (var message : messages) {
            var reply = business.run(message, this::credential);
            assertThat(reply.data().capability()).isEqualTo("assistant.capabilities");
        }

        assertThat(issued).hasValue(0);
        verifyNoInteractions(queries);
    }

    @Test
    void plannerIntentMustMatchTheSelectedCapability() {
        var mismatches = List.of(
                new MdsBusinessQuery.Proposal(MdsBusinessQuery.Intent.CAPABILITY_DISCOVERY, "flow.latest",
                        Map.of("ident", "")),
                new MdsBusinessQuery.Proposal(MdsBusinessQuery.Intent.BUSINESS_QUERY, "assistant.capabilities",
                        Map.of()));
        for (var proposal : mismatches) {
            var business = new MdsBusinessQuery(queries, (catalog, message) -> proposal);
            assertThatThrownBy(() -> business.run("了解当前能力", this::credential))
                .isInstanceOf(MdsBusinessQuery.Notice.class);
        }
        assertThat(issued).hasValue(0);
        verifyNoInteractions(queries);
    }

    @Test
    void capabilityDiscoveryIntentCannotFallThroughToAnUnfilteredLatestFlowQuery() {
        for (var message : List.of("有什么组合能力可以查询的", "你有什么组合能力")) {
            var discoveryProposal = new MdsBusinessQuery.Proposal(MdsBusinessQuery.Intent.CAPABILITY_DISCOVERY,
                    "flow.latest", Map.of("ident", ""));
            var wrongPlanner = new MdsBusinessQuery(queries, (catalog, question) -> discoveryProposal);
            assertThatThrownBy(() -> wrongPlanner.run(message, this::credential))
                .isInstanceOf(MdsBusinessQuery.Notice.class);
        }

        assertThat(issued).hasValue(0);
        verifyNoInteractions(queries);
    }

    @Test
    void guessedIdentifiersInvalidCapabilitiesAndMissingParametersNeverQueryMds() {
        for (var proposal : List.of(new MdsBusinessQuery.Proposal("flow.detail", Map.of("ident", "Y.0")),
                new MdsBusinessQuery.Proposal("flow.versions", Map.of()),
                new MdsBusinessQuery.Proposal("flow.versions", Map.of("ident", "X", "unexpected", "value")),
                new MdsBusinessQuery.Proposal("/utility/flow/deploy", Map.of("ident", "X.0")))) {
            var business = new MdsBusinessQuery(queries, (catalog, message) -> proposal);
            assertThatThrownBy(() -> business.run("帮我看一下 X.0", this::credential))
                .isInstanceOf(MdsBusinessQuery.Notice.class);
        }
        assertThat(issued).hasValue(0);
        verifyNoInteractions(queries);
    }

    @Test
    void aPlannerProposalWithMultipleIdentifiersIsRejectedBeforeMds() {
        var business = new MdsBusinessQuery(queries, (catalog, message) -> {
            assertThat(message).contains("X.0", "Y.0");
            return new MdsBusinessQuery.Proposal("flow.detail", Map.of("ident", "X.0"));
        });
        assertThatThrownBy(() -> business.run("查询流程详情：X.0 和 Y.0", this::credential))
            .isInstanceOf(MdsBusinessQuery.Notice.class)
            .hasMessageContaining("一个");
        assertThat(issued).hasValue(0);
    }

    @Test
    void followUpMayReuseOnlyTheSingleVersionedIdentifierFromThePreviousQuestion() {
        when(queries.flowDeployment("current-user", "P1.0")).thenReturn(
                new AgentQueryResult<>(1, List.of(new MdsQueries.Flow("P1.0", "Main", "Deployed")),
                        MdsQueries.SOURCE, "flow.deployment", "table"));
        var business = new MdsBusinessQuery(queries, (catalog, message, history) -> {
            assertThat(message).isEqualTo("那它的部署状态呢？");
            assertThat(history).hasSize(1);
            return new MdsBusinessQuery.Proposal("flow.deployment", Map.of("ident", "P1.0"));
        });

        var reply = business.run("那它的部署状态呢？", this::credential,
                List.of(new JdbcMdsConversationStore.Turn("查询流程详情 P1.0", "流程 P1.0 的详情。", java.time.Instant.now())));

        assertThat(reply.data().capability()).isEqualTo("flow.deployment");
        assertThat(reply.answer()).contains("P1.0", "已部署");
        assertThat(issued).hasValue(1);
    }

    @Test
    void followUpCannotReuseAnIdentifierFromOlderOrAmbiguousHistory() {
        var proposals = List.of(
                List.of(new JdbcMdsConversationStore.Turn("查询流程 P1.0", "详情", java.time.Instant.now()),
                        new JdbcMdsConversationStore.Turn("再查一下设备", "设备详情", java.time.Instant.now())),
                List.of(new JdbcMdsConversationStore.Turn("查询 P1.0 和 P2.0", "有多个结果", java.time.Instant.now())));
        for (var history : proposals) {
            var business = new MdsBusinessQuery(queries, (catalog, message,
                    turns) -> new MdsBusinessQuery.Proposal("flow.deployment", Map.of("ident", "P1.0")));
            assertThatThrownBy(() -> business.run("那它的部署状态呢？", this::credential, history))
                .isInstanceOf(MdsBusinessQuery.Notice.class)
                .hasMessageContaining("准确的业务标识");
        }
        assertThat(issued).hasValue(0);
        org.mockito.Mockito.verifyNoInteractions(queries);
    }

    @Test
    void previousIdentifierCannotOverrideAnIdentifierInTheCurrentMessage() {
        var business = new MdsBusinessQuery(queries, (catalog, message,
                history) -> new MdsBusinessQuery.Proposal("flow.deployment", Map.of("ident", "P1.0")));
        var history = List.of(new JdbcMdsConversationStore.Turn("查询流程详情 P1.0", "详情", java.time.Instant.now()));

        assertThatThrownBy(() -> business.run("查询 P2.0 的状态", this::credential, history))
            .isInstanceOf(MdsBusinessQuery.Notice.class)
            .hasMessageContaining("准确的业务标识");
        assertThat(issued).hasValue(0);
        org.mockito.Mockito.verifyNoInteractions(queries);
    }

    @Test
    void deploymentResponseUsesTheBusinessStatusReturnedByMds() {
        when(queries.flowDeployment("current-user", "P1.0")).thenReturn(
                new AgentQueryResult<>(1, List.of(new MdsQueries.Flow("P1.0", "Main", "WaitForDeploy")),
                        MdsQueries.SOURCE, "flow.deployment", "table"));
        var business = new MdsBusinessQuery(queries,
                (catalog, message) -> new MdsBusinessQuery.Proposal("flow.deployment", Map.of("ident", "P1.0")));
        assertThat(business.run("P1.0 已经部署了吗？", this::credential).answer()).contains("P1.0", "待部署");
    }

    @Test
    void anUnsupportedPlannerProposalReportsTheSupportedScope() {
        var business = new MdsBusinessQuery(queries,
                (catalog, message) -> new MdsBusinessQuery.Proposal("unsupported", Map.of()));
        assertThatThrownBy(() -> business.run("看看设备现在的运行状态", this::credential))
            .isInstanceOf(MdsBusinessQuery.Notice.class)
            .hasMessageContaining("最新版流程");
        assertThat(issued).hasValue(0);
    }

    @Test
    void allBusinessQueriesUseThePlannerBeforeMds() {
        when(queries.flowVersions("current-user", "P1")).thenReturn(
                new AgentQueryResult<>(0, List.of(), MdsQueries.SOURCE, "flow.versions", "table"));
        when(queries.flowDeployment("current-user", "P1.0")).thenReturn(
                new AgentQueryResult<>(0, List.of(), MdsQueries.SOURCE, "flow.deployment", "table"));
        when(queries.equipment("current-user", "EQP01")).thenReturn(
                new AgentQueryResult<>(1, List.of(new MdsQueries.Equipment("EQP01", List.of())),
                        "MDS", "equipment.master", "detail"));
        when(queries.flowDetail("current-user", "P1.0")).thenReturn(
                new AgentQueryResult<>(1, List.of(new MdsQueries.FlowDetail("P1.0", "P1", "0", "", "Main", 0, List.of())),
                        MdsQueries.DETAIL_SOURCE, "flow.detail", "detail"));
        var business = new MdsBusinessQuery(queries, (catalog, message) -> {
            if (message.contains("历史版本")) {
                return new MdsBusinessQuery.Proposal("flow.versions", Map.of("ident", "P1"));
            }
            if (message.contains("部署状态")) {
                return new MdsBusinessQuery.Proposal("flow.deployment", Map.of("ident", "P1.0"));
            }
            if (message.contains("设备")) {
                return new MdsBusinessQuery.Proposal("equipment.master", Map.of("ident", "EQP01"));
            }
            return new MdsBusinessQuery.Proposal("flow.detail", Map.of("ident", "P1.0"));
        });

        assertThat(business.run("查询流程历史版本：P1", this::credential).data().capability()).isEqualTo("flow.versions");
        assertThat(business.run("查询流程部署状态：P1.0", this::credential).data().capability()).isEqualTo("flow.deployment");
        assertThat(business.run("查询设备主数据：EQP01", this::credential).answer()).contains("EQP01");
        assertThat(business.run("P1.0", this::credential).data().capability()).isEqualTo("flow.detail");
        assertThat(issued).hasValue(4);
    }

    @Test
    void plannerCanRouteEquipmentListAndStepMasterData() {
        when(queries.equipmentList("current-user")).thenReturn(
                new AgentQueryResult<>(691, List.of(
                        new MdsQueries.EquipmentRow("EQP01", "FAB_A", "Normal", "Deployed")),
                        "equipment-list", "equipment.list", "table"));
        when(queries.stepMaster("current-user", "ACME_NOR_MEAS02.0")).thenReturn(
                new AgentQueryResult<>(1, List.of(new MdsQueries.StepMaster("ACME_NOR_MEAS02.0",
                        "", "NORMAL MEASUREMENT", "KK-MEASURE", "Measurement", "Deployed")),
                        "step-list", "step.master", "detail"));
        var business = new MdsBusinessQuery(queries, (catalog, message) -> message.contains("设备列表")
                ? new MdsBusinessQuery.Proposal("equipment.list", Map.of())
                : new MdsBusinessQuery.Proposal("step.master", Map.of("ident", "ACME_NOR_MEAS02.0")));

        assertThat(business.run("查询设备列表", this::credential).data().capability()).isEqualTo("equipment.list");
        assertThat(business.run("查询步骤 ACME_NOR_MEAS02.0", this::credential).answer())
                .contains("ACME_NOR_MEAS02.0");
    }

    @Test
    void plannerCannotPassAnEquipmentFilterThatTheListQueryIgnores() {
        when(queries.equipmentList("current-user")).thenReturn(
                new AgentQueryResult<>(1, List.of(), "equipment-list", "equipment.list", "table"));
        var business = new MdsBusinessQuery(queries, (catalog, message) ->
                new MdsBusinessQuery.Proposal("equipment.list", Map.of("ident", "EQP01")));

        assertThatThrownBy(() -> business.run("查询设备列表 EQP01", this::credential))
                .isInstanceOf(MdsBusinessQuery.Notice.class);
        assertThat(issued).hasValue(0);
        verifyNoInteractions(queries);
    }

    @Test
    void plannerCanRouteACombinedFlowAndStepQuestion() {
        when(queries.flowStepOverview("current-user", "B08DDFOXDWOXB.0")).thenReturn(
                new AgentQueryResult<>(1, List.of(new MdsQueries.FlowStepOverview("B08DDFOXDWOXB.0", "1000.100",
                        "ACME_NOR_MEAS02.0", "NORMAL MEASUREMENT", "KK-MEASURE", "Measurement", "Deployed")),
                        "flow-detail + step-master", "flow.step.overview", "matrix"));
        var business = new MdsBusinessQuery(queries,
                (catalog, message) -> new MdsBusinessQuery.Proposal("flow.step.overview", Map.of("ident", "B08DDFOXDWOXB.0")));

        var result = business.run("B08DDFOXDWOXB.0 有哪些步骤，每个步骤的能力和部署状态是什么？", this::credential);

        assertThat(result.data().capability()).isEqualTo("flow.step.overview");
        assertThat(result.answer()).contains("步骤").contains("B08DDFOXDWOXB.0");
        assertThat(issued).hasValue(1);
    }

    @Test
    void plannerCanRouteCpoDetailsAndCombinedCpoStepQuestions() {
        when(queries.cpoFlowDetail("current-user", "P1.0")).thenReturn(new AgentQueryResult<>(1,
                List.of(new MdsQueries.CpoFlowDetail("P1.0", "P1", "0", "CPO", 1,
                        List.of(new MdsQueries.CpoOperation("10", "ROUTE.0", "STEP.0", "Process", "CAP-1",
                                "Deposit", "LR.0", "PLAN", "SPEC", List.of())))),
                "/utility/cpo-flow/searchDetail", MdsCapabilityCatalog.CPO_FLOW_DETAIL, "detail"));
        when(queries.cpoOperationOverview("current-user", "P1.0")).thenReturn(new AgentQueryResult<>(1,
                List.of(new MdsQueries.CpoOperationOverview("P1.0", "10", "ROUTE.0", "STEP.0", "Deposit",
                        "CAP-1", "Process", "Deployed", "LR.0", "PLAN", "SPEC")),
                "cpo-detail + step-master", MdsCapabilityCatalog.CPO_OPERATION_OVERVIEW, "matrix"));
        var business = new MdsBusinessQuery(queries, (catalog, message) -> message.contains("route")
                ? new MdsBusinessQuery.Proposal(MdsCapabilityCatalog.CPO_FLOW_DETAIL, Map.of("ident", "P1.0"))
                : new MdsBusinessQuery.Proposal(MdsCapabilityCatalog.CPO_OPERATION_OVERVIEW, Map.of("ident", "P1.0")));

        var detail = business.run("查询 CPO route 配置 P1.0", this::credential);
        var overview = business.run("查看 CPO 每个操作对应的步骤能力和状态 P1.0", this::credential);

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
        var business = new MdsBusinessQuery(queries, (catalog, message) ->
                new MdsBusinessQuery.Proposal("flow.versions", Map.of("ident", "P1")));

        var reply = business.run("查询流程历史版本 P1", this::credential);

        assertThat(reply.criterion()).isEqualTo("P1");
        assertThat(reply.data().capability()).isEqualTo("flow.versions");
        assertThat(issued).hasValue(1);
    }

    private String credential() {
        issued.incrementAndGet();
        return "current-user";
    }

}
