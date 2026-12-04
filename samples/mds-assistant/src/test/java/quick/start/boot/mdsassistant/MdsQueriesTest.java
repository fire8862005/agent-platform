package quick.start.boot.mdsassistant;

import java.util.List;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class MdsQueriesTest {

    private final RestClient.Builder http = RestClient.builder().baseUrl("http://mds.test");

    private final MockRestServiceServer server = MockRestServiceServer.bindTo(http).build();

    @Test
    void equipmentMasterDataUsesTheSameReadPermissionAsTheMdsPage() {
        server.expect(requestTo("http://mds.test/api/EQ01/SvcGetObjectInfo"))
            .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer user-mds-token"))
            .andExpect(header("MPERM_OP_ID", "Equipment_Search"))
            .andExpect(content().json("{\"ident\":\"EQP01\",\"productionDataFlag\":false}"))
            .andRespond(withSuccess("""
                    {"code":0,"body":{"ident":"EQP01","fabIdent":"FAB_B","eqpKind":"Normal","curSetupState":"Deployed"}}
                    """, MediaType.APPLICATION_JSON));
        var data = new MdsQueries(http.build()).equipment("user-mds-token", "EQP01");
        assertThat(data.capability()).isEqualTo("equipment.master");
        assertThat(data.displayMode()).isEqualTo("detail");
        assertThat(data.rows()).singleElement().satisfies(row -> {
            assertThat(row.ident()).isEqualTo("EQP01");
            assertThat(row.fields()).contains(new MdsDetailProjections.Field("所属工厂", "FAB_B"));
        });
        server.verify();
    }

    @Test
    void getObjectInfoDistinguishesExactNotFoundFromOther400And403() {
        // 1. Exact not found -> total = 0
        server.expect(requestTo("http://mds.test/api/EQ01/SvcGetObjectInfo"))
            .andExpect(header("MPERM_OP_ID", "Equipment_Search"))
            .andRespond(withSuccess("""
                    {"code":400,"message":"Equipment [MISSING_EQP] does not exist"}
                    """, MediaType.APPLICATION_JSON));
        var missing = new MdsQueries(http.build()).equipment("user-mds-token", "MISSING_EQP");
        assertThat(missing.total()).isZero();
        assertThat(missing.rows()).isEmpty();
        server.verify();

        // 2. Ordinary 400 validation error -> must throw, not swallow as empty
        server.reset();
        server.expect(requestTo("http://mds.test/api/EQ01/SvcGetObjectInfo")).andRespond(withSuccess("""
                {"code":400,"message":"Invalid argument format"}
                """, MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> new MdsQueries(http.build()).equipment("user-mds-token", "BAD_EQP"))
            .isInstanceOf(IllegalStateException.class);
        server.verify();

        // 3. 403 -> QueryDenied
        server.reset();
        server.expect(requestTo("http://mds.test/api/EQ01/SvcGetObjectInfo")).andRespond(withSuccess("""
                {"code":403,"message":"Forbidden"}
                """, MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> new MdsQueries(http.build()).equipment("user-mds-token", "DENIED_EQP"))
            .isInstanceOf(MdsQueries.QueryDenied.class);
        server.verify();
    }

    @Test
    void getObjectInfoFailsClosedOnMalformedSuccessPayloadsAndCompositeParentsNeverReturnEmpty() {
        var malformedResponses = List.of("{\"code\":0}", "{\"code\":0,\"body\":null}", "{\"code\":0,\"body\":{}}",
                "{\"code\":0,\"body\":[]}", "{\"code\":0,\"body\":\"EQP01\"}",
                "{\"code\":0,\"body\":{\"ident\":\"OTHER_EQP\"}}");
        for (var payload : malformedResponses) {
            server.reset();
            server.expect(requestTo("http://mds.test/api/EQ01/SvcGetObjectInfo"))
                .andExpect(header("MPERM_OP_ID", "Equipment_Search"))
                .andRespond(withSuccess(payload, MediaType.APPLICATION_JSON));
            assertThatThrownBy(() -> new MdsQueries(http.build()).equipment("user-mds-token", "EQP01"))
                .as("payload=%s", payload)
                .isInstanceOf(IllegalStateException.class);
            server.verify();
        }

        // Composite parent encountering malformed success payload MUST fail instead of
        // returning empty or calling downstream
        server.reset();
        server.expect(requestTo("http://mds.test/api/PR03/SvcGetObjectInfo"))
            .andExpect(header("MPERM_OP_ID", "Product_Search"))
            .andRespond(withSuccess("{\"code\":0,\"body\":{}}", MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> new MdsQueries(http.build()).productProcessOverview("user-mds-token", "PROD_A.0"))
            .isInstanceOf(IllegalStateException.class);
        server.verify();

        // CN retains changeNoticeId fallback when ident is absent
        server.reset();
        server.expect(requestTo("http://mds.test/api/CN/SvcGetObjectInfo"))
            .andExpect(header("MPERM_OP_ID", "Change_Notice_Search"))
            .andRespond(withSuccess(
                    "{\"code\":0,\"body\":{\"changeNoticeId\":\"CN_FALLBACK\",\"curSetupState\":\"Deployed\"}}",
                    MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://mds.test/api/CN/SvcGetCnContents"))
            .andRespond(withSuccess("{\"code\":0,\"body\":[]}", MediaType.APPLICATION_JSON));
        var cn = new MdsQueries(http.build()).changeNoticeOverview("user-mds-token", "CN_FALLBACK");
        assertThat(cn.total()).isEqualTo(1);
        assertThat(cn.rows().getFirst().ident()).isEqualTo("CN_FALLBACK");
        server.verify();
    }

    @Test
    void equipmentListUsesTheMdsAccessControlEndpoint() {
        server.expect(requestTo("http://mds.test/utility/aac/eqp/list"))
            .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer user-mds-token"))
            .andRespond(withSuccess("""
                    {"code":0,"body":[
                    {"ident":"EQP01","eqpCategory":"Measurement","curWorkState":"NotInWork","curSetupState":"Deployed"},
                    {"ident":"EQP02","eqpCategory":"Inspection","curWorkState":"Run","curSetupState":"WaitForDeploy"}]}
                    """, MediaType.APPLICATION_JSON));
        var result = new MdsQueries(http.build()).equipmentList("user-mds-token");
        assertThat(result.total()).isEqualTo(2);
        assertThat(result.capability()).isEqualTo("equipment.list");
        assertThat(result.rows()).containsExactly(
                new MdsQueries.EquipmentRow("EQP01", "Measurement", "NotInWork", "Deployed"),
                new MdsQueries.EquipmentRow("EQP02", "Inspection", "Run", "WaitForDeploy"));
        server.verify();
    }

    @Test
    void stepMasterDataFiltersTheRealStepEndpointByIdentAndProjectsDetailOverview() {
        server.expect(requestTo("http://mds.test/utility/flow/step/searchStepList"))
            .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer user-mds-token"))
            .andRespond(withSuccess("""
                    {"code":0,"body":[
                    {"ident":"STEP.0","description":"etch","stepName":"ETCH","capabilityIdent":"CAP-1",
                     "stepType":"Process","curSetupState":"Deployed"},
                    {"ident":"OTHER.0","stepName":"OTHER"}]}
                    """, MediaType.APPLICATION_JSON));
        var result = new MdsQueries(http.build()).stepMaster("user-mds-token", "STEP.0");
        assertThat(result.total()).isEqualTo(1);
        assertThat(result.displayMode()).isEqualTo("detail");
        assertThat(result.rows().getFirst().ident()).isEqualTo("STEP.0");
        assertThat(result.rows().getFirst().fields()).contains(new MdsDetailProjections.Field("步骤名称", "ETCH"),
                new MdsDetailProjections.Field("能力", "CAP-1"));
        server.verify();
    }

    @Test
    void queriesLatestFlowsAsTheCallingUserAndProjectsBusinessFields() {
        server.expect(requestTo("http://mds.test/utility/flow/searchFlowList"))
            .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer user-mds-token"))
            .andRespond(withSuccess(
                    """
                            {"code":0,"body":[{"ident":"P1.01","processId":"P1","procType":"Main","curSetupState":"Deployed","id":123}]}
                            """,
                    MediaType.APPLICATION_JSON));
        var result = new MdsQueries(http.build()).flows("user-mds-token", "P1");
        assertThat(result.total()).isEqualTo(1);
        assertThat(result.rows()).containsExactly(new MdsQueries.Flow("P1.01", "Main", "Deployed"));
        server.verify();
    }

    @Test
    void deniedPermissionDoesNotFallBackToAnotherIdentity() {
        server.expect(requestTo("http://mds.test/utility/flow/searchFlowList"))
            .andRespond(withStatus(HttpStatus.FORBIDDEN));
        assertThatThrownBy(() -> new MdsQueries(http.build()).flows("restricted-token", ""))
            .isInstanceOf(MdsQueries.QueryDenied.class);
        server.verify();
    }

    @Test
    void versionHistoryUsesTheSameReadEndpointAndKeepsOnlyTheRequestedProcess() {
        server.expect(requestTo("http://mds.test/utility/flow/searchFlowList"))
            .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer user-mds-token"))
            .andExpect(content().json("{\"processId\":\"\",\"lastVersionFlag\":false}"))
            .andRespond(withSuccess("""
                    {"code":0,"body":[{"ident":"P1.0","processId":"P1","curSetupState":"Deployed"},
                    {"ident":"P1.1","processId":"P1","curSetupState":"WaitForDeploy"},
                    {"ident":"P10.0","processId":"P10"}]}
                    """, MediaType.APPLICATION_JSON));
        var result = new MdsQueries(http.build()).flowVersions("user-mds-token", "P1");
        assertThat(result.total()).isEqualTo(2);
        assertThat(result.capability()).isEqualTo("flow.versions");
        assertThat(result.rows()).extracting(MdsQueries.Flow::ident).containsExactly("P1.0", "P1.1");
        server.verify();
    }

    @Test
    void deploymentStatusUsesTheExactVersionEvenWhenANewerVersionExists() {
        server.expect(requestTo("http://mds.test/utility/flow/searchFlowList"))
            .andExpect(content().json("{\"processId\":\"\",\"lastVersionFlag\":false}"))
            .andRespond(withSuccess("""
                    {"code":0,"body":[{"ident":"P1.0","curSetupState":"Deployed"},
                    {"ident":"P1.1","curSetupState":"WaitForDeploy"}]}
                    """, MediaType.APPLICATION_JSON));
        var data = new MdsQueries(http.build()).flowDeployment("user-mds-token", "P1.0");
        assertThat(data.rows()).containsExactly(new MdsQueries.Flow("P1.0", "", "Deployed"));
        assertThat(data.capability()).isEqualTo("flow.deployment");
        server.verify();
    }

    @Test
    void queriesFlowDetailThroughTheRealMdsEndpointAndProjectsDetailOverview() {
        server.expect(requestTo("http://mds.test/utility/flow/searchFlowDetail"))
            .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer user-mds-token"))
            .andExpect(content().json("{\"ident\":\"B08DDFOXDWOXB.0\"}"))
            .andRespond(withSuccess(
                    "{\"code\":0,\"body\":{\"ident\":\"B08DDFOXDWOXB.0\",\"processId\":\"B08DDFOXDWOXB\",\"version\":\"0\",\"description\":\"test flow\",\"procType\":\"Main\",\"operationList\":[{\"opeNo\":\"10\",\"stepId\":\"STEP-1\"}]}}",
                    MediaType.APPLICATION_JSON));
        var result = new MdsQueries(http.build()).flowDetail("user-mds-token", "B08DDFOXDWOXB.0");
        assertThat(result.total()).isEqualTo(1);
        assertThat(result.displayMode()).isEqualTo("detail");
        var overview = result.rows().getFirst();
        assertThat(overview.ident()).isEqualTo("B08DDFOXDWOXB.0");
        assertThat(overview.sections()).singleElement().satisfies(section -> {
            assertThat(section.totalCount()).isEqualTo(1);
            assertThat(section.rows()).singleElement().satisfies(r -> {
                assertThat(r.get("operationNo")).isEqualTo("10");
                assertThat(r.get("stepId")).isEqualTo("STEP-1");
            });
        });
        server.verify();
    }

    @Test
    void flowStepOverviewReadsAll51OperationsBeforeProjectionAndKeepsDomainCountInvariant() {
        var opsJson = IntStream.rangeClosed(1, 51)
            .mapToObj(i -> "{\"opeNo\":\"" + i + "\",\"stepIdent\":\"" + (i == 51 ? "STEP_51.0" : "STEP_COMMON.0")
                    + "\"}")
            .collect(java.util.stream.Collectors.joining(","));
        server.expect(requestTo("http://mds.test/utility/flow/searchFlowDetail"))
            .andExpect(content().json("{\"ident\":\"FLOW_51.0\"}"))
            .andRespond(withSuccess(
                    "{\"code\":0,\"body\":{\"ident\":\"FLOW_51.0\",\"procType\":\"Main\",\"operationList\":[" + opsJson
                            + "]}}",
                    MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://mds.test/utility/flow/step/searchStepList"))
            .andExpect(content().json("{\"idents\":[\"STEP_COMMON.0\",\"STEP_51.0\"],\"productionDataFlag\":false}"))
            .andRespond(withSuccess(
                    """
                            {"code":0,"body":[
                              {"ident":"STEP_COMMON.0","stepName":"COMMON","capabilityIdent":"CAP-C","stepType":"Process","curSetupState":"Deployed"},
                              {"ident":"STEP_51.0","stepName":"TAIL_51","capabilityIdent":"CAP-51","stepType":"Measure","curSetupState":"WaitForDeploy"}
                            ]}
                            """,
                    MediaType.APPLICATION_JSON));

        var queries = new MdsQueries(http.build());
        var result = queries.flowStepOverview("user-mds-token", "FLOW_51.0");

        assertThat(result.total()).isEqualTo(1);
        assertThat(result.displayMode()).isEqualTo("detail");
        assertThat(result.source()).contains("searchFlowDetail", "searchStepList");
        var overview = result.rows().getFirst();
        assertThat(overview.fields()).contains(new MdsDetailProjections.Field("操作总数", "51"),
                new MdsDetailProjections.Field("已关联步骤", "51"), new MdsDetailProjections.Field("未关联步骤", "0"));
        assertThat(overview.sections()).singleElement().satisfies(section -> {
            assertThat(section.totalCount()).isEqualTo(51);
            assertThat(section.rows()).hasSize(50);
            assertThat(section.truncationNote()).contains("50", "51");
        });
        server.verify();

        // Pure projection limit invariance across 10 / 50 / 51
        var flow = new MdsQueries.FlowReadModel("FLOW_51.0", "FLOW_51", "0", "", "Main", IntStream.rangeClosed(1, 51)
            .mapToObj(i -> new MdsQueries.FlowOperation(String.valueOf(i), i == 51 ? "STEP_51.0" : "STEP_COMMON.0"))
            .toList());
        var steps = java.util.Map.of("STEP_COMMON.0",
                new MdsQueries.StepMaster("STEP_COMMON.0", "", "COMMON", "CAP-C", "Process", "Deployed"), "STEP_51.0",
                new MdsQueries.StepMaster("STEP_51.0", "", "TAIL_51", "CAP-51", "Measure", "WaitForDeploy"));
        assertThat(MdsDetailProjections.projectFlowStepOverview(flow, steps, 10).sections().getFirst().rows())
            .hasSize(10);
        assertThat(MdsDetailProjections.projectFlowStepOverview(flow, steps, 51).sections().getFirst().rows())
            .hasSize(51);
        assertThat(MdsDetailProjections.projectFlowStepOverview(flow, steps, 51).sections().getFirst().truncationNote())
            .isEmpty();
    }

    @Test
    void cpoFlowDetailAndOperationOverviewProjectUnifiedDetailOverview() {
        server.expect(requestTo("http://mds.test/utility/cpo-flow/searchDetail"))
            .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer user-mds-token"))
            .andRespond(withSuccess("""
                    {"code":0,"body":{"ident":"P1.0","processId":"P1","version":"0",
                    "operationList":[{"opeNo":"10","routeIdent":"ROUTE.2","stepIdent":"STEP.1",
                    "stepType":"Process","capabilityIdent":"CAP-1","defaultEdcPlanIdentInProcess":"PLAN"},
                    {"opeNo":"20","stepIdent":"MISSING.0","stepType":"Inspection"}]}}
                    """, MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://mds.test/utility/flow/step/searchStepList"))
            .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer user-mds-token"))
            .andExpect(content().json("{\"idents\":[\"STEP.1\",\"MISSING.0\"],\"productionDataFlag\":false}"))
            .andRespond(withSuccess("""
                    {"code":0,"body":[{"ident":"STEP.1","stepName":"Deposit","capabilityIdent":"CAP-1",
                    "stepType":"Process","curSetupState":"Deployed"},{"ident":"UNRELATED.0","stepName":"Other"}]}
                    """, MediaType.APPLICATION_JSON));

        var result = new MdsQueries(http.build()).cpoOperationOverview("user-mds-token", "P1.0");

        assertThat(result.capability()).isEqualTo("cpo.operation.overview");
        assertThat(result.displayMode()).isEqualTo("detail");
        assertThat(result.total()).isEqualTo(1);
        var overview = result.rows().getFirst();
        assertThat(overview.fields()).contains(new MdsDetailProjections.Field("对应操作总数", "2"),
                new MdsDetailProjections.Field("已关联步骤", "1"), new MdsDetailProjections.Field("未关联步骤", "1"));
        assertThat(overview.sections().getFirst().rows()).hasSize(2);
        assertThat(overview.sections().getFirst().rows().get(0).get("stepName")).isEqualTo("Deposit");
        assertThat(overview.sections().getFirst().rows().get(1).get("stepName")).isEqualTo("");
        server.verify();
    }

    @Test
    void changeNoticeOverviewJoinsCnHeaderAndContentsAndHandlesEmptyContents() {
        server.expect(requestTo("http://mds.test/api/CN/SvcGetObjectInfo"))
            .andExpect(header("MPERM_OP_ID", "Change_Notice_Search"))
            .andExpect(content().json("{\"ident\":\"CN_001\",\"productionDataFlag\":false}"))
            .andRespond(withSuccess("""
                    {"code":0,"body":{"ident":"CN_001","description":"Release Q4","curSetupState":"WaitForDeploy",
                    "curWorkState":"InWork","ownerIdent":"alice"}}
                    """, MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://mds.test/api/CN/SvcGetCnContents"))
            .andExpect(header("MPERM_OP_ID", "Change_Notice_Search"))
            .andExpect(content().json("{\"ident\":\"CN_001\",\"productionDataFlag\":false}"))
            .andRespond(withSuccess(
                    """
                            {"code":0,"body":[
                              {"changeNoticeId":"CN_001","className":"Step","objIdent":"STEP.0","description":"Etch","objState":"Deployed","objActiveState":"Active"},
                              {"changeNoticeId":"CN_001","className":"Process","objIdent":"FLOW.1","description":"Main","objState":"WaitForDeploy","objActiveState":"Inactive"}
                            ]}
                            """,
                    MediaType.APPLICATION_JSON));

        var result = new MdsQueries(http.build()).changeNoticeOverview("user-mds-token", "CN_001");
        assertThat(result.capability()).isEqualTo(MdsCapabilityCatalog.CN_OVERVIEW);
        assertThat(result.displayMode()).isEqualTo("detail");
        assertThat(result.total()).isEqualTo(1);
        var overview = result.rows().getFirst();
        assertThat(overview.ident()).isEqualTo("CN_001");
        assertThat(overview.fields()).contains(new MdsDetailProjections.Field("绑定对象总数", "2"),
                new MdsDetailProjections.Field("已部署", "1"), new MdsDetailProjections.Field("未部署", "1"));
        assertThat(overview.sections().getFirst().rows()).hasSize(2);
        server.verify();

        // Parent CN exists with empty contents -> total=1, section totalCount=0, notice
        // present
        server.reset();
        server.expect(requestTo("http://mds.test/api/CN/SvcGetObjectInfo")).andRespond(withSuccess("""
                {"code":0,"body":{"ident":"CN_EMPTY","description":"Empty","curSetupState":"EditSaved"}}
                """, MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://mds.test/api/CN/SvcGetCnContents"))
            .andRespond(withSuccess("{\"code\":0,\"body\":[]}", MediaType.APPLICATION_JSON));
        var emptyResult = new MdsQueries(http.build()).changeNoticeOverview("user-mds-token", "CN_EMPTY");
        assertThat(emptyResult.total()).isEqualTo(1);
        assertThat(emptyResult.rows().getFirst().sections().getFirst().totalCount()).isZero();
        assertThat(emptyResult.rows().getFirst().notices()).isNotEmpty();
        server.verify();
    }

    @Test
    void objectRelatedFlattensAllFourDirectionsWithExactReportPermissions() {
        server.expect(requestTo("http://mds.test/api/PC01/SvcRelatedObject"))
            .andExpect(header("MPERM_OP_ID", "Step_Report"))
            .andExpect(content().json("{\"ident\":\"STEP_A.0\"}"))
            .andRespond(withSuccess(
                    """
                            {"code":0,"body":{
                              "ident":"STEP_A.0",
                              "inUsedRelatedReport":{"label":"STEP_A.0","relatedReportChildrenList":[
                                {"classId":"PC03","count":2,"relatedReportChildrenList":[
                                  {"label":"FLOW_1.0","curSetupState":"Deployed","active":true,"reserve":false,"obsolete":false},
                                  {"label":"FLOW_2.1","curSetupState":"WaitForDeploy","active":false,"reserve":true,"obsolete":false}
                                ]}
                              ]},
                              "inUsedProductionRelatedReport":{"label":"STEP_A.0","relatedReportChildrenList":[
                                {"classId":"PC03","count":1,"relatedReportChildrenList":[
                                  {"label":"FLOW_1.0","curSetupState":"Deployed","active":true,"reserve":false,"obsolete":false}
                                ]}
                              ]},
                              "usingRelatedReport":{"label":"STEP_A.0","relatedReportChildrenList":[
                                {"classId":"EQ22","count":1,"relatedReportChildrenList":[
                                  {"label":"CAP_1","curSetupState":"Deployed"}
                                ]}
                              ]},
                              "usingProductionRelatedReport":{"label":"STEP_A.0","relatedReportChildrenList":[]}
                            }}
                            """,
                    MediaType.APPLICATION_JSON));

        var result = new MdsQueries(http.build()).objectRelated("user-mds-token", "step", "STEP_A.0");
        assertThat(result.capability()).isEqualTo(MdsCapabilityCatalog.OBJECT_RELATED);
        assertThat(result.total()).isEqualTo(1);
        var overview = result.rows().getFirst();
        assertThat(overview.fields()).contains(new MdsDetailProjections.Field("当前视图-被引用数", "2"),
                new MdsDetailProjections.Field("生产视图-被引用数", "1"), new MdsDetailProjections.Field("当前视图-依赖数", "1"),
                new MdsDetailProjections.Field("生产视图-依赖数", "0"));
        assertThat(overview.sections().get(0).totalCount()).isEqualTo(3);
        assertThat(overview.sections().get(1).totalCount()).isEqualTo(1);
        assertThat(overview.statusLabel()).isEqualTo("报告已返回");
        server.verify();

        // Empty 4-tree related report MUST NOT claim "已找到" and MUST explicitly mark
        // existence unverified
        server.reset();
        server.expect(requestTo("http://mds.test/api/PC01/SvcRelatedObject"))
            .andExpect(header("MPERM_OP_ID", "Step_Report"))
            .andRespond(withSuccess("""
                    {"code":0,"body":{
                      "ident":"DOES_NOT_EXIST.0",
                      "inUsedRelatedReport":{"relatedReportChildrenList":[]},
                      "inUsedProductionRelatedReport":{"relatedReportChildrenList":[]},
                      "usingRelatedReport":{"relatedReportChildrenList":[]},
                      "usingProductionRelatedReport":{"relatedReportChildrenList":[]}
                    }}
                    """, MediaType.APPLICATION_JSON));
        var emptyRelated = new MdsQueries(http.build()).objectRelated("user-mds-token", "step", "DOES_NOT_EXIST.0");
        assertThat(emptyRelated.total()).isEqualTo(1);
        var emptyOv = emptyRelated.rows().getFirst();
        assertThat(emptyOv.statusLabel()).isEqualTo("存在性未核验");
        assertThat(emptyOv.statusLabel()).doesNotContain("已找到");
        assertThat(emptyOv.notices()).anyMatch(n -> n.contains("不校验对象是否存在"));
        server.verify();
    }

    @Test
    void sameVersionOffLrcpRefEnforcesDistinctSearchAndReportOperationContracts() {
        var queries = new MdsQueries(http.build(), false);
        var ref = MdsObjectType.LRCP.resolve("LRCP_A", false);
        assertThat(ref.queryIdent()).isEqualTo("LRCP_A.0");
        assertThat(ref.objectInfoResponseIdent()).isEqualTo("LRCP_A");

        // 1. SvcGetObjectInfo: Logical_Recipe_Search, accepts only LRCP_A
        server.expect(requestTo("http://mds.test/api/EQ10/SvcGetObjectInfo"))
            .andExpect(header("MPERM_OP_ID", "Logical_Recipe_Search"))
            .andExpect(content().json("{\"ident\":\"LRCP_A.0\",\"productionDataFlag\":false}"))
            .andRespond(withSuccess("{\"code\":0,\"body\":{\"ident\":\"LRCP_A\"}}", MediaType.APPLICATION_JSON));
        assertThat(queries.getObjectInfo(ref, "tok")).isPresent();
        server.verify();

        // 2. Swapped response LRCP_A.0 on SvcGetObjectInfo MUST be rejected
        server.reset();
        server.expect(requestTo("http://mds.test/api/EQ10/SvcGetObjectInfo"))
            .andRespond(withSuccess("{\"code\":0,\"body\":{\"ident\":\"LRCP_A.0\"}}", MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> queries.getObjectInfo(ref, "tok")).isInstanceOf(IllegalStateException.class);
        server.verify();

        // 3. SvcRelatedObject: Logical_Recipe_Report, accepts only LRCP_A.0
        server.reset();
        server.expect(requestTo("http://mds.test/api/EQ10/SvcRelatedObject"))
            .andExpect(header("MPERM_OP_ID", "Logical_Recipe_Report"))
            .andExpect(content().json("{\"ident\":\"LRCP_A.0\"}"))
            .andRespond(withSuccess("{\"code\":0,\"body\":{\"ident\":\"LRCP_A.0\"}}", MediaType.APPLICATION_JSON));
        assertThat(queries.relatedObject(ref, "tok").path("ident").asText()).isEqualTo("LRCP_A.0");
        server.verify();

        // 4. Swapped response LRCP_A on SvcRelatedObject MUST be rejected
        server.reset();
        server.expect(requestTo("http://mds.test/api/EQ10/SvcRelatedObject"))
            .andRespond(withSuccess("{\"code\":0,\"body\":{\"ident\":\"LRCP_A\"}}", MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> queries.relatedObject(ref, "tok")).isInstanceOf(IllegalStateException.class);
        server.verify();
    }

    @Test
    void lrcpVersionOnAndMachineRecipeNamespaceRulesAreDeterministic() {
        // LRCP version-on: LRCP_A -> LRCP_A.0 for both query and objectInfo response
        var onRef = MdsObjectType.LRCP.resolve("LRCP_A", true);
        assertThat(onRef.queryIdent()).isEqualTo("LRCP_A.0");
        assertThat(onRef.objectInfoResponseIdent()).isEqualTo("LRCP_A.0");
        assertThat(MdsObjectType.LRCP.resolve("LRCP_A.2", true).objectInfoResponseIdent()).isEqualTo("LRCP_A.2");

        // LRCP version-off: explicit non-zero version rejected
        assertThatThrownBy(() -> MdsObjectType.LRCP.resolve("LRCP_A.1", false))
            .isInstanceOf(MdsObjectType.InvalidIdentException.class);
        assertThat(MdsObjectType.LRCP.resolve("LRCP_A.0", false).objectInfoResponseIdent()).isEqualTo("LRCP_A");

        // Machine Recipe namespace rules
        assertThat(MdsObjectType.RECIPE.resolve("RCP_A", false).queryIdent()).isEqualTo("Default.RCP_A.0");
        assertThat(MdsObjectType.RECIPE.resolve("NS1.RCP_A", false).queryIdent()).isEqualTo("NS1.RCP_A.0");
        assertThat(MdsObjectType.RECIPE.resolve("NS1.RCP_A.0", false).queryIdent()).isEqualTo("NS1.RCP_A.0");
        assertThat(MdsObjectType.RECIPE.resolve("NS1.RCP_A.2", true).queryIdent()).isEqualTo("NS1.RCP_A.2");

        // Two segments with numeric tail (RCP_A.0) rejected to avoid RCP_A.0.0 bug
        assertThatThrownBy(() -> MdsObjectType.RECIPE.resolve("RCP_A.0", false))
            .isInstanceOf(MdsObjectType.InvalidIdentException.class)
            .hasMessageContaining("命名空间");
        assertThatThrownBy(() -> MdsObjectType.RECIPE.resolve("RCP_A.2", true))
            .isInstanceOf(MdsObjectType.InvalidIdentException.class)
            .hasMessageContaining("命名空间");
        // Non-zero version when version-off rejected
        assertThatThrownBy(() -> MdsObjectType.RECIPE.resolve("Default.RCP_A.2", false))
            .isInstanceOf(MdsObjectType.InvalidIdentException.class);
        // Too many dots rejected
        assertThatThrownBy(() -> MdsObjectType.RECIPE.resolve("A.B.C.0", true))
            .isInstanceOf(MdsObjectType.InvalidIdentException.class);

        // Product Search vs Report permissions
        var prodRef = MdsObjectType.PRODUCT.resolve("PROD_1.0", false);
        assertThat(prodRef.type().searchPermOpId()).isEqualTo("Product_Search");
        assertThat(prodRef.type().reportPermOpId()).isEqualTo("Product_Report");
    }

    @Test
    void relatedObjectTypeAllowlistRegexAndValidationStayInSyncAndImmutable() {
        var allowlisted = MdsObjectType.RELATED_OBJECT_TYPES;
        assertThat(allowlisted).hasSize(10);
        assertThatThrownBy(() -> allowlisted.add("formula")).isInstanceOf(UnsupportedOperationException.class);

        var regex = java.util.regex.Pattern.compile(MdsObjectType.RELATED_TYPE_REGEX);
        for (MdsObjectType type : MdsObjectType.values()) {
            if (allowlisted.contains(type.key())) {
                assertThat(regex.matcher(type.key()).matches()).isTrue();
                assertThat(MdsObjectType.requireRelatedType(type.key())).isEqualTo(type);
            }
            else {
                assertThat(regex.matcher(type.key()).matches()).isFalse();
                assertThatThrownBy(() -> MdsObjectType.requireRelatedType(type.key()))
                    .isInstanceOf(MdsObjectType.InvalidIdentException.class);
            }
        }

        for (String invalid : List.of("formula", "admin", "", "   ")) {
            assertThat(regex.matcher(invalid).matches()).isFalse();
            assertThatThrownBy(() -> MdsObjectType.requireRelatedType(invalid))
                .isInstanceOf(MdsObjectType.InvalidIdentException.class)
                .hasMessageContaining(String.join("/", allowlisted));
        }
        assertThatThrownBy(() -> MdsObjectType.requireRelatedType(null))
            .isInstanceOf(MdsObjectType.InvalidIdentException.class)
            .hasMessageContaining(String.join("/", allowlisted));
    }

    @Test
    void productProcessOverviewReadsAll51OperationsHandlesMissingDefaultFlowAndFailClosesOn403() {
        // 1. 51 operations with distinct 51st step
        var opsJson = IntStream.rangeClosed(1, 51)
            .mapToObj(i -> "{\"opeNo\":\"" + i + "\",\"stepIdent\":\"" + (i == 51 ? "STEP_51.0" : "STEP_1.0") + "\"}")
            .collect(java.util.stream.Collectors.joining(","));
        server.expect(requestTo("http://mds.test/api/PR03/SvcGetObjectInfo"))
            .andExpect(header("MPERM_OP_ID", "Product_Search"))
            .andExpect(content().json("{\"ident\":\"PROD_A.0\",\"productionDataFlag\":false}"))
            .andRespond(withSuccess("""
                    {"code":0,"body":{"ident":"PROD_A.0","productId":"PROD_A","version":"0","productType":"Main",
                    "productGroupIdent":"GRP1","defaultProcessIdent":"FLOW_51.0","curSetupState":"Deployed"}}
                    """, MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://mds.test/utility/flow/searchFlowDetail"))
            .andExpect(content().json("{\"ident\":\"FLOW_51.0\"}"))
            .andRespond(
                    withSuccess("{\"code\":0,\"body\":{\"ident\":\"FLOW_51.0\",\"operationList\":[" + opsJson + "]}}",
                            MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://mds.test/utility/flow/step/searchStepList"))
            .andExpect(content().json("{\"idents\":[\"STEP_1.0\",\"STEP_51.0\"],\"productionDataFlag\":false}"))
            .andRespond(withSuccess(
                    """
                            {"code":0,"body":[
                              {"ident":"STEP_1.0","stepName":"S1","capabilityIdent":"C1","stepType":"Process","curSetupState":"Deployed"},
                              {"ident":"STEP_51.0","stepName":"S51","capabilityIdent":"C51","stepType":"Measure","curSetupState":"Deployed"}
                            ]}
                            """,
                    MediaType.APPLICATION_JSON));

        var result = new MdsQueries(http.build()).productProcessOverview("tok", "PROD_A.0");
        assertThat(result.total()).isEqualTo(1);
        var overview = result.rows().getFirst();
        assertThat(overview.fields()).contains(new MdsDetailProjections.Field("流程操作总数", "51"),
                new MdsDetailProjections.Field("已关联步骤", "51"));
        assertThat(overview.sections().getFirst().totalCount()).isEqualTo(51);
        assertThat(overview.sections().getFirst().rows()).hasSize(50);
        server.verify();

        // 2. Product without defaultProcessIdent skips downstream flow/step HTTP calls
        server.reset();
        server.expect(requestTo("http://mds.test/api/PR03/SvcGetObjectInfo"))
            .andRespond(withSuccess(
                    """
                            {"code":0,"body":{"ident":"PROD_NOFLOW.0","productType":"Test","defaultProcessIdent":"","curSetupState":"EditSaved"}}
                            """,
                    MediaType.APPLICATION_JSON));
        var noFlow = new MdsQueries(http.build()).productProcessOverview("tok", "PROD_NOFLOW.0");
        assertThat(noFlow.total()).isEqualTo(1);
        assertThat(noFlow.rows().getFirst().sections().getFirst().totalCount()).isZero();
        assertThat(noFlow.rows().getFirst().notices()).anyMatch(n -> n.contains("未绑定默认流程"));
        server.verify();

        // 3. Intermediate 403 on flow detail fails closed as QueryDenied
        server.reset();
        server.expect(requestTo("http://mds.test/api/PR03/SvcGetObjectInfo")).andRespond(withSuccess("""
                {"code":0,"body":{"ident":"PROD_DENY.0","defaultProcessIdent":"FLOW_X.0"}}
                """, MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://mds.test/utility/flow/searchFlowDetail"))
            .andRespond(withStatus(HttpStatus.FORBIDDEN));
        assertThatThrownBy(() -> new MdsQueries(http.build()).productProcessOverview("tok", "PROD_DENY.0"))
            .isInstanceOf(MdsQueries.QueryDenied.class);
        server.verify();
    }

    @Test
    void lrcpDetailAndResolutionOverviewsReflectAllThreeDeploymentStatesWithoutFabricatedEdcColumns() {
        // 1. lrcp.detail multi-section
        server.expect(requestTo("http://mds.test/api/EQ10/SvcGetObjectInfo"))
            .andExpect(header("MPERM_OP_ID", "Logical_Recipe_Search"))
            .andExpect(content().json("{\"ident\":\"LRCP_A.0\",\"productionDataFlag\":false}"))
            .andRespond(withSuccess(
                    """
                            {"code":0,"body":{"ident":"LRCP_A","lrcpId":"LRCP_A","version":"0","resolutionType":"Normal",
                            "chamberFlowMode":"Single","multipleChamberSupport":false,"curSetupState":"Deployed",
                            "defaultSetList":[{"seqNo":0,"rcpIdent":"Default.RCP_1.0","edcPlanIdent":"PLAN_1","edcSpecIdent":"SPEC_1","description":"default"}],
                            "specialSetList":[{"seqNo":1,"eqpIdent":"EQP01","rcpIdent":"Default.RCP_2.0","edcSpecIdent":"SPEC_2"}]}}
                            """,
                    MediaType.APPLICATION_JSON));
        var detail = new MdsQueries(http.build(), false).lrcpDetail("tok", "LRCP_A");
        assertThat(detail.total()).isEqualTo(1);
        assertThat(detail.rows().getFirst().sections()).hasSize(2);
        assertThat(detail.rows().getFirst().sections().get(0).rows().getFirst().get("seqNo")).isEqualTo(0);
        server.verify();

        // 2. lrcp.equipment.overview with 3 deployment states and no fake EDC columns
        server.reset();
        server.expect(requestTo("http://mds.test/api/EQ10/SvcGetObjectInfo")).andRespond(withSuccess("""
                {"code":0,"body":{"ident":"LRCP_A","resolutionType":"Normal","curSetupState":"Deployed"}}
                """, MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://mds.test/utility/recipe/resolution/query"))
            .andExpect(content().json("{\"lrcpIdent\":\"LRCP_A\"}"))
            .andRespond(withSuccess(
                    """
                            {"code":0,"body":[
                              {"lrcpIdent":"LRCP_A","eqpIdent":"EQ1","rcpIdent":"R1","resolutionType":"Normal","priority":0,"peAreaIdent":"A1","state":"Deployed"},
                              {"lrcpIdent":"LRCP_A","eqpIdent":"EQ2","rcpIdent":"R2","resolutionType":"Normal","priority":1,"peAreaIdent":"A1","state":"WaitForDeploy"},
                              {"lrcpIdent":"LRCP_A","eqpIdent":"EQ3","rcpIdent":"R3","resolutionType":"Normal","priority":2,"peAreaIdent":"A1","state":"FailToDeploy"}
                            ]}
                            """,
                    MediaType.APPLICATION_JSON));
        var lrcpEqp = new MdsQueries(http.build(), false).lrcpEquipmentOverview("tok", "LRCP_A");
        assertThat(lrcpEqp.total()).isEqualTo(1);
        var ov = lrcpEqp.rows().getFirst();
        assertThat(ov.fields()).contains(new MdsDetailProjections.Field("映射总数", "3"),
                new MdsDetailProjections.Field("已部署", "1"), new MdsDetailProjections.Field("待部署", "1"),
                new MdsDetailProjections.Field("部署失败", "1"));
        assertThat(ov.sections().getFirst().columns()).extracting(MdsDetailProjections.Column::key)
            .doesNotContain("defaultEdcPlan", "defaultEdcSpec");
        assertThat(ov.sections().getFirst().rows().getFirst().get("priority")).isEqualTo(0);
        server.verify();

        // 3. equipment.recipe.overview with empty resolution retains parent summary
        server.reset();
        server.expect(requestTo("http://mds.test/api/EQ01/SvcGetObjectInfo"))
            .andExpect(header("MPERM_OP_ID", "Equipment_Search"))
            .andRespond(withSuccess(
                    """
                            {"code":0,"body":{"ident":"EQP_EMPTY","fabIdent":"FAB1","eqpKind":"Normal","curSetupState":"Deployed"}}
                            """,
                    MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://mds.test/utility/recipe/resolution/query"))
            .andExpect(content().json("{\"eqpIdent\":\"EQP_EMPTY\"}"))
            .andRespond(withSuccess("{\"code\":0,\"body\":[]}", MediaType.APPLICATION_JSON));
        var eqpRes = new MdsQueries(http.build()).equipmentRecipeOverview("tok", "EQP_EMPTY");
        assertThat(eqpRes.total()).isEqualTo(1);
        assertThat(eqpRes.rows().getFirst().ident()).isEqualTo("EQP_EMPTY");
        assertThat(eqpRes.rows().getFirst().sections().getFirst().totalCount()).isZero();
        server.verify();
    }

    @Test
    void edcPlanFormulaOverviewUsesSameMainViewBatchQuerySkipsEmptyPreservesDomainCountsAndNeverFallsBack() {
        // 1. 55 data items referencing 52 distinct formulas (F1..F52): queries first 50
        // in single batch, reports 2 skipped & 1 missing
        var itemsJson = IntStream.rangeClosed(1, 55)
            .mapToObj(i -> "{\"seqNo\":" + i + ",\"edcItemName\":\"ITEM_" + i + "\",\"unit\":\"nm\",\"formulaIdent\":\""
                    + (i <= 52 ? "F_" + i : "") + "\"}")
            .collect(java.util.stream.Collectors.joining(","));
        // Return 49 formulas (omit F_50 to verify missing formula reporting) + 1
        // unrelated F_999 (must be filtered out)
        var formulasJson = IntStream.rangeClosed(1, 49)
            .mapToObj(i -> "{\"ident\":\"F_" + i + "\",\"formulaId\":\"F_" + i
                    + "\",\"inputType\":\"DOUBLE\",\"outputType\":\"DOUBLE\",\"expression\":\"x+" + i
                    + "\",\"curSetupState\":\"WaitForDeploy\"}")
            .collect(java.util.stream.Collectors.joining(","))
                + ",{\"ident\":\"F_999\",\"formulaId\":\"F_999\",\"expression\":\"ignored\"}";

        server.expect(requestTo("http://mds.test/api/EQ12/SvcGetObjectInfo"))
            .andExpect(header("MPERM_OP_ID", "EDC_Plan_Search"))
            .andExpect(content().json("{\"ident\":\"PLAN_55\",\"productionDataFlag\":false}"))
            .andRespond(withSuccess(
                    "{\"code\":0,\"body\":{\"ident\":\"PLAN_55\",\"edcPlanId\":\"PLAN_55\",\"edcType\":\"Inline\",\"curSetupState\":\"WaitForDeploy\",\"dataItemList\":["
                            + itemsJson + "]}}",
                    MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://mds.test/api/EQ14/SvcSearchObjectInfo"))
            .andExpect(header("MPERM_OP_ID", "Calculation_Formula_Search"))
            .andExpect(request -> {
                var body = request.getBody().toString();
                assertThat(body).contains("\"productionDataFlag\":false");
                assertThat(body).contains("\"F_1\"", "\"F_50\"");
                assertThat(body).doesNotContain("\"F_51\"", "\"F_52\"");
            })
            .andRespond(withSuccess("{\"code\":0,\"body\":[" + formulasJson + "]}", MediaType.APPLICATION_JSON));

        var result = new MdsQueries(http.build()).edcPlanFormulaOverview("tok", "PLAN_55");
        assertThat(result.total()).isEqualTo(1);
        var ov = result.rows().getFirst();
        assertThat(ov.fields()).contains(new MdsDetailProjections.Field("量测项总数", "55"),
                new MdsDetailProjections.Field("引用不同公式数", "52"), new MdsDetailProjections.Field("已查询公式数", "50"),
                new MdsDetailProjections.Field("已关联公式数", "49"), new MdsDetailProjections.Field("未返回公式数", "1"),
                new MdsDetailProjections.Field("超限未查公式数", "2"));
        assertThat(ov.sections().getFirst().totalCount()).isEqualTo(55);
        assertThat(ov.sections().getFirst().rows()).hasSize(50);
        assertThat(ov.notices()).hasSize(2);
        server.verify();

        // 2. Empty formula references skip EQ14/SvcSearchObjectInfo completely
        server.reset();
        server.expect(requestTo("http://mds.test/api/EQ12/SvcGetObjectInfo"))
            .andRespond(withSuccess(
                    """
                            {"code":0,"body":{"ident":"PLAN_NO_F","dataItemList":[{"seqNo":1,"edcItemName":"I1","formulaIdent":""}]}}
                            """,
                    MediaType.APPLICATION_JSON));
        var noFormula = new MdsQueries(http.build()).edcPlanFormulaOverview("tok", "PLAN_NO_F");
        assertThat(noFormula.total()).isEqualTo(1);
        assertThat(noFormula.rows().getFirst().fields()).contains(new MdsDetailProjections.Field("引用不同公式数", "0"));
        server.verify();

        // 3. Batch failure throws directly and NEVER falls back to per-item
        // SvcGetObjectInfo
        server.reset();
        server.expect(requestTo("http://mds.test/api/EQ12/SvcGetObjectInfo"))
            .andRespond(withSuccess(
                    """
                            {"code":0,"body":{"ident":"PLAN_FAIL","dataItemList":[{"seqNo":1,"edcItemName":"I1","formulaIdent":"F_1"}]}}
                            """,
                    MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://mds.test/api/EQ14/SvcSearchObjectInfo"))
            .andRespond(withSuccess("{\"code\":500,\"message\":\"internal error\"}", MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> new MdsQueries(http.build()).edcPlanFormulaOverview("tok", "PLAN_FAIL"))
            .isInstanceOf(IllegalStateException.class);
        server.verify();
    }

    @Test
    void edcSpecAndFormulaDetailsPreserveZeroNumericLimits() {
        server.expect(requestTo("http://mds.test/api/EQ13/SvcGetObjectInfo"))
            .andExpect(header("MPERM_OP_ID", "EDC_Specifications_Search"))
            .andRespond(withSuccess(
                    """
                            {"code":0,"body":{"ident":"SPEC_01","edcSpecId":"SPEC_01","curSetupState":"Deployed",
                            "specItemList":[{"seqNo":0,"edcItemName":"CD","chartId":"C1","targetValue":0.0,"specLowerLimit":0.0,"specUpperLimit":10.5}]}}
                            """,
                    MediaType.APPLICATION_JSON));
        var spec = new MdsQueries(http.build()).edcSpecDetail("tok", "SPEC_01");
        assertThat(spec.total()).isEqualTo(1);
        var item = spec.rows().getFirst().sections().getFirst().rows().getFirst();
        assertThat(item.get("seqNo")).isEqualTo(0);
        assertThat(item.get("targetValue")).isEqualTo(0.0);
        assertThat(item.get("specLowerLimit")).isEqualTo(0.0);
        server.verify();

        // Formula direct endpoint & Product master direct endpoint
        server.reset();
        server.expect(requestTo("http://mds.test/api/EQ14/SvcGetObjectInfo"))
            .andExpect(header("MPERM_OP_ID", "Calculation_Formula_Search"))
            .andExpect(content().json("{\"ident\":\"F_ZERO\",\"productionDataFlag\":false}"))
            .andRespond(withSuccess(
                    """
                            {"code":0,"body":{"ident":"F_ZERO","formulaId":"F_ZERO","inputType":"DOUBLE","outputType":"DOUBLE","expression":"x*0","curSetupState":"Deployed"}}
                            """,
                    MediaType.APPLICATION_JSON));
        var formula = new MdsQueries(http.build()).edcFormulaDetail("tok", "F_ZERO");
        assertThat(formula.total()).isEqualTo(1);
        assertThat(formula.rows().getFirst().fields()).contains(new MdsDetailProjections.Field("公式表达式", "x*0"));
        server.verify();

        server.reset();
        server.expect(requestTo("http://mds.test/api/PR03/SvcGetObjectInfo"))
            .andExpect(header("MPERM_OP_ID", "Product_Search"))
            .andRespond(withSuccess(
                    """
                            {"code":0,"body":{"ident":"PROD_Z.0","productId":"PROD_Z","version":"0","productType":"Production","defaultProcessIdent":"FLOW_1.0","curSetupState":"Deployed"}}
                            """,
                    MediaType.APPLICATION_JSON));
        var product = new MdsQueries(http.build()).productMaster("tok", "PROD_Z.0");
        assertThat(product.total()).isEqualTo(1);
        assertThat(product.rows().getFirst().fields()).contains(new MdsDetailProjections.Field("默认流程", "FLOW_1.0"));
        server.verify();
    }

    @Test
    void objectTypeResolvesVersionControlModesAndProjectionDomainCountsAreInvariantToDisplayLimit() {
        // R01: LRCP version control false vs true
        var lrcpOff = MdsObjectType.LRCP.resolve("LRCP_A", false);
        assertThat(lrcpOff.queryIdent()).isEqualTo("LRCP_A.0");
        assertThat(lrcpOff.objectInfoResponseIdent()).isEqualTo("LRCP_A");
        var lrcpOn = MdsObjectType.LRCP.resolve("LRCP_A", true);
        assertThat(lrcpOn.queryIdent()).isEqualTo("LRCP_A.0");
        assertThat(lrcpOn.objectInfoResponseIdent()).isEqualTo("LRCP_A.0");

        // R02: Machine Recipe namespace + version resolution & 2-segment numeric
        // rejection
        var rcpBareOff = MdsObjectType.RECIPE.resolve("RCP_A", false);
        assertThat(rcpBareOff.queryIdent()).isEqualTo("Default.RCP_A.0");
        assertThat(rcpBareOff.objectInfoResponseIdent()).isEqualTo("RCP_A");
        var rcpNsOn = MdsObjectType.RECIPE.resolve("NS1.RCP_A", true);
        assertThat(rcpNsOn.queryIdent()).isEqualTo("NS1.RCP_A.0");
        assertThat(rcpNsOn.objectInfoResponseIdent()).isEqualTo("NS1.RCP_A.0");
        assertThatThrownBy(() -> MdsObjectType.RECIPE.resolve("RCP_A.0", false))
            .isInstanceOf(MdsObjectType.InvalidIdentException.class);

        // Pure-function projection limit invariance: changing display limit from 10 to 50
        // never changes domain counts
        var items = IntStream.rangeClosed(1, 55)
            .mapToObj(
                    i -> new MdsQueries.EdcPlanItem(i, "ITEM_" + i, "Data", "Normal", "DOUBLE", "nm", "F_" + i, "", ""))
            .toList();
        var plan = new MdsQueries.EdcPlanReadModel("PLAN_INV", "PLAN_INV", "Inline", "Spec", "", "FAB1", "DEPT1",
                "Deployed", "", items);
        var allRefs = IntStream.rangeClosed(1, 55).mapToObj(i -> "F_" + i).toList();
        var queried = allRefs.subList(0, 50);
        var formulasByIdent = IntStream.rangeClosed(1, 49)
            .boxed()
            .collect(java.util.stream.Collectors.toMap(i -> "F_" + i, i -> new MdsQueries.FormulaReadModel("F_" + i,
                    "F_" + i, "DOUBLE", "DOUBLE", "x+" + i, "", "Deployed")));
        var assoc = MdsDetailProjections.associateEdcPlanFormulas(plan, allRefs, queried, formulasByIdent);
        var view10 = MdsDetailProjections.projectEdcPlanFormulaOverview(plan, assoc, 10);
        var view50 = MdsDetailProjections.projectEdcPlanFormulaOverview(plan, assoc, 50);
        assertThat(view10.fields()).isEqualTo(view50.fields());
        assertThat(view10.sections().getFirst().totalCount()).isEqualTo(55);
        assertThat(view10.sections().getFirst().rows()).hasSize(10);
        assertThat(view50.sections().getFirst().totalCount()).isEqualTo(55);
        assertThat(view50.sections().getFirst().rows()).hasSize(50);
    }

    @Test
    void compositeFlowStepOverviewPropagatesRemainingDeadlineToRealDownstreamHttpCalls() throws Exception {
        var stepCalls = new java.util.concurrent.atomic.AtomicInteger();
        var httpServer = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        try {
            httpServer.createContext(MdsQueries.DETAIL_SOURCE, exchange -> {
                try {
                    Thread.sleep(150);
                }
                catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
                byte[] body = """
                        {"code":0,"body":{"ident":"FLOW_SLOW.1","processId":"FLOW_SLOW","version":"1","description":"Slow Flow","procType":"Main","operationList":[{"opeNo":"10","stepIdent":"STEP_1.1"}]}}
                        """
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            httpServer.createContext(MdsQueries.STEP_SOURCE, exchange -> {
                stepCalls.incrementAndGet();
                try {
                    Thread.sleep(600);
                }
                catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
                byte[] body = """
                        {"code":0,"body":[{"ident":"STEP_1.1","stepName":"Etch","capabilityIdent":"CAP1","stepType":"Main","curSetupState":"Deployed"}]}
                        """
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            httpServer.start();

            String baseUrl = "http://127.0.0.1:" + httpServer.getAddress().getPort();
            var httpClient = java.net.http.HttpClient.newBuilder()
                .connectTimeout(java.time.Duration.ofSeconds(2))
                .build();
            // Default per-request readTimeout is 5s, far larger than 350ms composite
            // deadline.
            // Step 1 uses ~150ms, leaving ~200ms for Step 2, which sleeps 600ms and MUST
            // time out at HTTP layer.
            var factory = new MdsDeadlineHttpRequestFactory(httpClient, java.time.Duration.ofSeconds(5));
            var realClient = RestClient.builder().requestFactory(factory).baseUrl(baseUrl).build();
            var mdsQueries = new MdsQueries(realClient, false, java.time.Duration.ofMillis(350));

            long startNanos = System.nanoTime();
            assertThatThrownBy(() -> mdsQueries.flowStepOverview("user-mds-token", "FLOW_SLOW.1")).isInstanceOf(
                    quick.start.boot.agentplatform.core.BusinessQueryPlanExecutor.PlanDeadlineExceededException.class);
            long elapsedMs = java.time.Duration.ofNanos(System.nanoTime() - startNanos).toMillis();

            assertThat(stepCalls).hasValue(1);
            assertThat(elapsedMs).isLessThan(2000L);
        }
        finally {
            httpServer.stop(0);
        }
    }

    @Test
    void compositeFlowStepOverviewDoesNotMisclassifyPerRequestTimeoutAsCompositeDeadline() throws Exception {
        var httpServer = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        try {
            httpServer.createContext(MdsQueries.DETAIL_SOURCE, exchange -> {
                byte[] body = """
                        {"code":0,"body":{"ident":"FLOW_REQ_TO.1","processId":"FLOW_REQ_TO","version":"1","description":"Req Timeout","procType":"Main","operationList":[{"opeNo":"10","stepIdent":"STEP_1.1"}]}}
                        """
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            httpServer.createContext(MdsQueries.STEP_SOURCE, exchange -> {
                try {
                    Thread.sleep(600);
                }
                catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
                byte[] body = "{\"code\":0,\"body\":[]}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            httpServer.start();

            String baseUrl = "http://127.0.0.1:" + httpServer.getAddress().getPort();
            var httpClient = java.net.http.HttpClient.newBuilder()
                .connectTimeout(java.time.Duration.ofSeconds(2))
                .build();
            // Composite deadline (5s) is much longer than per-request read timeout
            // (200ms).
            // Step 2 hits independent read timeout and must fail closed as
            // ResourceAccessException,
            // NOT PlanDeadlineExceededException.
            var factory = new MdsDeadlineHttpRequestFactory(httpClient, java.time.Duration.ofMillis(200));
            var realClient = RestClient.builder().requestFactory(factory).baseUrl(baseUrl).build();
            var mdsQueries = new MdsQueries(realClient, false, java.time.Duration.ofSeconds(5));

            long startNanos = System.nanoTime();
            assertThatThrownBy(() -> mdsQueries.flowStepOverview("user-mds-token", "FLOW_REQ_TO.1"))
                .isInstanceOf(org.springframework.web.client.ResourceAccessException.class)
                .isNotInstanceOf(
                        quick.start.boot.agentplatform.core.BusinessQueryPlanExecutor.PlanDeadlineExceededException.class);
            long elapsedMs = java.time.Duration.ofNanos(System.nanoTime() - startNanos).toMillis();
            assertThat(elapsedMs).isLessThan(2000L);
        }
        finally {
            httpServer.stop(0);
        }
    }

    @Test
    void compositeFlowStepOverviewDoesNotMisclassifyConnectTimeoutBeforeDeadlineAsCompositeDeadline() throws Exception {
        var httpServer = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        try {
            httpServer.createContext(MdsQueries.DETAIL_SOURCE, exchange -> {
                byte[] body = """
                        {"code":0,"body":{"ident":"FLOW_CT.1","processId":"FLOW_CT","version":"1","description":"Connect Timeout","procType":"Main","operationList":[{"opeNo":"10","stepIdent":"STEP_1.1"}]}}
                        """
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            httpServer.start();

            var now = new java.util.concurrent.atomic.AtomicReference<>(
                    java.time.Instant.parse("2026-12-04T00:00:00Z"));
            var mutableClock = new java.time.Clock() {
                @Override
                public java.time.ZoneId getZone() {
                    return java.time.ZoneOffset.UTC;
                }

                @Override
                public java.time.Clock withZone(java.time.ZoneId zone) {
                    return this;
                }

                @Override
                public java.time.Instant instant() {
                    return now.get();
                }
            };

            String baseUrl = "http://127.0.0.1:" + httpServer.getAddress().getPort();
            var httpClient = java.net.http.HttpClient.newBuilder()
                .connectTimeout(java.time.Duration.ofSeconds(4))
                .build();
            // Default production config: defaultReadTimeout = 20s, compositeTimeout =
            // 20s,
            // connectTimeout = 4s.
            var deadlineFactory = new MdsDeadlineHttpRequestFactory(httpClient, java.time.Duration.ofSeconds(20),
                    mutableClock);
            var clampedOnStep2 = new java.util.concurrent.atomic.AtomicBoolean();
            var connectElapsed = new java.util.concurrent.atomic.AtomicReference<>(java.time.Duration.ofSeconds(4));

            org.springframework.http.client.ClientHttpRequestFactory factory = (uri, method) -> {
                var delegate = deadlineFactory.createRequest(uri, method);
                if (MdsQueries.STEP_SOURCE.equals(uri.getPath())) {
                    clampedOnStep2
                        .set(MdsDeadlineHttpRequestFactory.ACTIVE_BUDGET.get().wasLastRequestClampedByDeadline());
                    return new org.springframework.http.client.AbstractClientHttpRequest() {
                        @Override
                        public org.springframework.http.HttpMethod getMethod() {
                            return delegate.getMethod();
                        }

                        @Override
                        public java.net.URI getURI() {
                            return delegate.getURI();
                        }

                        @Override
                        protected java.io.OutputStream getBodyInternal(HttpHeaders headers) {
                            return new java.io.ByteArrayOutputStream();
                        }

                        @Override
                        protected org.springframework.http.client.ClientHttpResponse executeInternal(
                                HttpHeaders headers) throws java.io.IOException {
                            now.updateAndGet(t -> t.plus(connectElapsed.get()));
                            throw new java.net.http.HttpConnectTimeoutException("HTTP connect timed out");
                        }
                    };
                }
                return delegate;
            };

            var client = RestClient.builder().requestFactory(factory).baseUrl(baseUrl).build();
            var mdsQueries = new MdsQueries(client, false, java.time.Duration.ofSeconds(20), mutableClock);

            // 1. Connect timeout fires at 4s while 16s remain on composite deadline ->
            // must
            // fail closed as ResourceAccessException, NOT PlanDeadlineExceededException,
            // even though lastRequestClampedByDeadline is true.
            assertThatThrownBy(() -> mdsQueries.flowStepOverview("user-mds-token", "FLOW_CT.1"))
                .isInstanceOf(org.springframework.web.client.ResourceAccessException.class)
                .isNotInstanceOf(
                        quick.start.boot.agentplatform.core.BusinessQueryPlanExecutor.PlanDeadlineExceededException.class)
                .hasRootCauseInstanceOf(java.net.http.HttpConnectTimeoutException.class);
            assertThat(clampedOnStep2).isTrue();

            // 2. When composite deadline has actually expired by the time connect timeout
            // fires -> must classify as PlanDeadlineExceededException.
            now.set(java.time.Instant.parse("2026-12-04T00:00:00Z"));
            connectElapsed.set(java.time.Duration.ofSeconds(20));
            assertThatThrownBy(() -> mdsQueries.flowStepOverview("user-mds-token", "FLOW_CT.1")).isInstanceOf(
                    quick.start.boot.agentplatform.core.BusinessQueryPlanExecutor.PlanDeadlineExceededException.class);
        }
        finally {
            httpServer.stop(0);
        }
    }

}
