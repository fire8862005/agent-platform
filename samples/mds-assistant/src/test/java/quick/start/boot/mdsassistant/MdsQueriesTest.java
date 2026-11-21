package quick.start.boot.mdsassistant;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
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
        assertThat(data.rows()).singleElement().satisfies(row -> {
            assertThat(row.ident()).isEqualTo("EQP01");
            assertThat(row.fields()).contains(new MdsQueries.Field("所属工厂", "FAB_B"));
        });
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
    void stepMasterDataFiltersTheRealStepEndpointByIdent() {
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
        assertThat(result.rows())
            .containsExactly(new MdsQueries.StepMaster("STEP.0", "etch", "ETCH", "CAP-1", "Process", "Deployed"));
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
    void queriesFlowDetailThroughTheRealMdsEndpointAndKeepsBusinessSummary() {
        server.expect(requestTo("http://mds.test/utility/flow/searchFlowDetail"))
            .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer user-mds-token"))
            .andExpect(content().json("{\"ident\":\"B08DDFOXDWOXB.0\"}"))
            .andRespond(withSuccess(
                    "{\"code\":0,\"body\":{\"ident\":\"B08DDFOXDWOXB.0\",\"processId\":\"B08DDFOXDWOXB\",\"version\":\"0\",\"description\":\"test flow\",\"procType\":\"Main\",\"operationList\":[{\"opeNo\":\"10\",\"stepId\":\"STEP-1\"}]}}",
                    MediaType.APPLICATION_JSON));
        var result = new MdsQueries(http.build()).flowDetail("user-mds-token", "B08DDFOXDWOXB.0");
        assertThat(result.total()).isEqualTo(1);
        assertThat(result.rows()).containsExactly(new MdsQueries.FlowDetail("B08DDFOXDWOXB.0", "B08DDFOXDWOXB", "0",
                "test flow", "Main", 1, List.of(new MdsQueries.FlowOperation("10", "STEP-1"))));
        server.verify();
    }

    @Test
    void flowStepOverviewJoinsFlowOperationsWithStepMasterData() {
        server.expect(requestTo("http://mds.test/utility/flow/searchFlowDetail"))
            .andExpect(content().json("{\"ident\":\"B08DDFOXDWOXB.0\"}"))
            .andRespond(withSuccess("""
                    {"code":0,"body":{"ident":"B08DDFOXDWOXB.0","operationList":[
                    {"opeNo":"1000.100","stepIdent":"ACME_NOR_MEAS02.0"}]}}
                    """, MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://mds.test/utility/flow/step/searchStepList"))
            .andExpect(content().json("{\"idents\":[\"ACME_NOR_MEAS02.0\"],\"productionDataFlag\":false}"))
            .andRespond(withSuccess("""
                    {"code":0,"body":[{"ident":"ACME_NOR_MEAS02.0","stepName":"NORMAL MEASUREMENT",
                    "capabilityIdent":"KK-MEASURE","stepType":"Measurement","curSetupState":"Deployed"}]}
                    """, MediaType.APPLICATION_JSON));

        var result = new MdsQueries(http.build()).flowStepOverview("user-mds-token", "B08DDFOXDWOXB.0");

        assertThat(result.total()).isEqualTo(1);
        assertThat(result.displayMode()).isEqualTo("matrix");
        assertThat(result.source()).contains("searchFlowDetail", "searchStepList");
        assertThat(result.rows()).containsExactly(new MdsQueries.FlowStepOverview("B08DDFOXDWOXB.0", "1000.100",
                "ACME_NOR_MEAS02.0", "NORMAL MEASUREMENT", "KK-MEASURE", "Measurement", "Deployed"));
        server.verify();
    }

    @Test
    void cpoFlowDetailReadsCorrespondingOperationDataFromMds() {
        server.expect(requestTo("http://mds.test/utility/cpo-flow/searchDetail"))
            .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer user-mds-token"))
            .andExpect(content().json("{\"ident\":\"P1.0\"}"))
            .andRespond(withSuccess("""
                    {"code":0,"body":{"ident":"P1.0","processId":"P1","version":"0",
                    "description":"CPO flow","operationList":[{"opeNo":"10","routeIdent":"ROUTE.2",
                    "stepIdent":"STEP.1","stepType":"Process","capabilityIdent":"CAP-1",
                    "opeDescriptionInProcess":"Deposit","defaultLrcpIdentInProcess":"LRCP.0",
                    "defaultEdcPlanIdentInProcess":"EDC-PLAN","defaultEdcSpecIdentInProcess":"EDC-SPEC",
                    "opeCorrespondingListInProcess":["20,Group-A"]}]}}
                    """, MediaType.APPLICATION_JSON));

        var result = new MdsQueries(http.build()).cpoFlowDetail("user-mds-token", "P1.0");

        assertThat(result.capability()).isEqualTo("cpo.flow.detail");
        assertThat(result.rows()).containsExactly(new MdsQueries.CpoFlowDetail("P1.0", "P1", "0", "CPO flow", 1,
                List.of(new MdsQueries.CpoOperation("10", "ROUTE.2", "STEP.1", "Process", "CAP-1", "Deposit", "LRCP.0",
                        "EDC-PLAN", "EDC-SPEC", List.of("20,Group-A")))));
        server.verify();
    }

    @Test
    void cpoOperationOverviewJoinsOnlyTheStepsReferencedByCpoOperations() {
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
        assertThat(result.total()).isEqualTo(2);
        assertThat(result.rows()).containsExactly(
                new MdsQueries.CpoOperationOverview("P1.0", "10", "ROUTE.2", "STEP.1", "Deposit", "CAP-1", "Process",
                        "Deployed", "", "PLAN", ""),
                new MdsQueries.CpoOperationOverview("P1.0", "20", "", "MISSING.0", "", "", "Inspection", "", "", "",
                        ""));
        server.verify();
    }

}
