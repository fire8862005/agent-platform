package quick.start.boot.mdsassistant;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.web.client.RestClient;
import quick.start.boot.agentplatform.core.AgentQueryResult;
import quick.start.boot.agentplatform.core.BusinessQueryCatalog;
import quick.start.boot.agentplatform.core.BusinessQueryPlanExecutor;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class MdsRouteStepOverviewTest {

    private static final String CAPABILITY = "route.step.overview";

    private final RestClient.Builder http = RestClient.builder().baseUrl("http://mds.test");

    private final MockRestServiceServer server = MockRestServiceServer.bindTo(http).build();

    private final ObjectMapper json = new ObjectMapper();

    private final AtomicInteger issued = new AtomicInteger();

    @Test
    void joinsOnlyReferencedVersionsInOperationOrderAndKeepsConfigurationSeparateFromStepData() {
        parent(List.of(
                Map.of("opeNo", "30", "stepIdent", "S2.2", "opeDescription", "route description", "defaultLrcpIdent",
                        "L.0", "defaultEdcPlanIdent", "PLAN", "defaultEdcSpecIdent", "SPEC"),
                Map.of("opeNo", "10", "stepIdent", "S1.1"), Map.of("opeNo", "20", "stepIdent", "S2.2"),
                Map.of("opeNo", "40", "stepIdent", ""), Map.of("opeNo", "50", "stepIdent", "MISSING.3")));
        batch(List.of("S2.2", "S1.1", "MISSING.3"),
                List.of(Map.of("ident", "S1.1", "stepName", "first", "curSetupState", "WaitForDeploy"),
                        Map.of("ident", "FOREIGN.1", "stepName", "must-not-leak"),
                        Map.of("ident", "S2.2", "stepName", "second", "capabilityIdent", "CAP", "stepType", "Process",
                                "curSetupState", "Deployed", "description", "step description", "secret", "hidden")));
        var data = execute();
        assertThat(data.capability()).isEqualTo(CAPABILITY);
        assertThat(data.source()).isEqualTo("/api/PC02/SvcGetObjectInfo + /utility/flow/step/searchStepList");
        assertThat(data.displayMode()).isEqualTo("detail");
        assertThat(data.total()).isOne();
        var detail = detail(data);
        assertThat(detail.ident()).isEqualTo("ROUTE.2");
        assertThat(detail.fields()).contains(new MdsDetailProjections.Field("版本", "2"),
                new MdsDetailProjections.Field("操作总数", "5"), new MdsDetailProjections.Field("已关联步骤操作数", "3"),
                new MdsDetailProjections.Field("未配置步骤操作数", "1"), new MdsDetailProjections.Field("未返回步骤操作数", "1"));
        var rows = detail.sections().getFirst().rows();
        assertThat(rows).extracting(row -> row.get("operationNo")).containsExactly("30", "10", "20", "40", "50");
        assertThat(rows.getFirst()).containsEntry("stepIdent", "S2.2")
            .containsEntry("stepName", "second")
            .containsEntry("capability", "CAP")
            .containsEntry("stepType", "Process")
            .containsEntry("state", "Deployed")
            .containsEntry("description", "route description")
            .containsEntry("logicalRecipe", "L.0")
            .containsEntry("edcPlan", "PLAN")
            .containsEntry("edcSpec", "SPEC")
            .containsEntry("linkStatus", "已关联");
        assertThat(rows.get(1)).containsEntry("state", "WaitForDeploy");
        assertThat(rows.get(3)).containsEntry("linkStatus", "未配置步骤").containsEntry("state", "");
        assertThat(rows.get(4)).containsEntry("linkStatus", "未返回步骤").containsEntry("stepName", "");
        assertThat(json.writeValueAsString(data)).doesNotContain("hidden", "secret", "must-not-leak");
        assertThat(issued).hasValue(1);
        server.verify();
    }

    @Test
    void displayTruncationDoesNotRemoveReferencesOrAlterCounts() {
        var operations = new ArrayList<Map<String, Object>>(IntStream.range(0, 50)
            .mapToObj(i -> Map.<String, Object>of("opeNo", String.valueOf(i), "stepIdent", "FIRST.1"))
            .toList());
        operations.add(Map.of("opeNo", "50", "stepIdent", "LAST.9"));
        parent(operations);
        batch(List.of("FIRST.1", "LAST.9"), List.of(Map.of("ident", "FIRST.1"), Map.of("ident", "LAST.9")));
        var detail = detail(execute());
        assertThat(detail.fields()).contains(new MdsDetailProjections.Field("操作总数", "51"),
                new MdsDetailProjections.Field("已关联步骤操作数", "51"));
        assertThat(detail.sections()).singleElement().satisfies(section -> {
            assertThat(section.rows()).hasSize(50);
            assertThat(section.totalCount()).isEqualTo(51);
            assertThat(section.truncationNote()).contains("51");
        });
        server.verify();
    }

    @Test
    void fiftyDistinctStepVersionsAreAllowedAndNormalizedDuplicatesDoNotConsumeBudget() {
        var ids = IntStream.range(0, 50).mapToObj(i -> "S" + i + ".1").toList();
        var operations = new ArrayList<Map<String, Object>>(
                ids.stream().map(id -> Map.<String, Object>of("stepIdent", id)).toList());
        operations.add(Map.of("stepIdent", " S0.1 "));
        operations.add(Map.of("stepIdent", "  "));
        parent(operations);
        batch(ids, ids.stream().map(id -> Map.of("ident", id)).toList());
        var detail = detail(execute());
        assertThat(detail.fields()).contains(new MdsDetailProjections.Field("已关联步骤操作数", "51"),
                new MdsDetailProjections.Field("未配置步骤操作数", "1"));
        server.verify();
    }

    @Test
    void fiftyOneReferencesRejectBeforeAnyStepReadRatherThanSilentlyDroppingTheLastReference() {
        parent(IntStream.range(0, 51).mapToObj(i -> Map.of("stepIdent", "S" + i + ".1")).toList());
        assertThatThrownBy(this::execute).isInstanceOf(IllegalStateException.class).hasMessageContaining("50");
        server.verify();
    }

    @Test
    void exactMissingParentStopsBeforeStepRead() {
        parentResponse(
                withSuccess(json.writeValueAsString(Map.of("code", 400, "message", "Route [ROUTE.2] does not exist")),
                        MediaType.APPLICATION_JSON));
        assertThat(execute().rows()).isEmpty();
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = { "absent", "null", "empty", "blank", "missingStep", "nullStep" })
    void absentOrUnconfiguredStepsDoNotTriggerABatchQuery(String shape) {
        var body = new HashMap<String, Object>(Map.of("ident", "ROUTE.2"));
        switch (shape) {
            case "null" -> body.put("operationList", null);
            case "empty" -> body.put("operationList", List.of());
            case "blank" -> body.put("operationList", List.of(Map.of("stepIdent", "  ")));
            case "missingStep" -> body.put("operationList", List.of(Map.of("opeNo", "1")));
            case "nullStep" ->
                body.put("operationList", List.of(java.util.Collections.singletonMap("stepIdent", null)));
            default -> {
            }
        }
        parentResponse(response(body));
        var detail = detail(execute());
        assertThat(detail.fields()).contains(new MdsDetailProjections.Field("已关联步骤操作数", "0"),
                new MdsDetailProjections.Field("未返回步骤操作数", "0"));
        assertThat(detail.sections().getFirst().totalCount())
            .isEqualTo(Set.of("blank", "missingStep", "nullStep").contains(shape) ? 1 : 0);
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = { "STEP", "STEP.x", "http://other", "../escape" })
    void invalidReturnedStepVersionRejectsTheWholeBatchBeforeAnyStepRead(String ident) {
        parent(List.of(Map.of("stepIdent", "VALID.1"), Map.of("stepIdent", ident)));
        assertThatThrownBy(this::execute).isInstanceOf(IllegalStateException.class);
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = { "missing", "unknown", "noVersion", "badVersion" })
    void invalidInputRejectsBeforeIssuingCredentials(String shape) {
        Map<String, String> arguments = switch (shape) {
            case "missing" -> Map.of();
            case "unknown" -> Map.of("ident", "ROUTE.2", "url", "http://other");
            case "noVersion" -> Map.of("ident", "ROUTE");
            default -> Map.of("ident", "ROUTE.x");
        };
        assertThatThrownBy(() -> assembly().exposedExecutor(Set.of(CAPABILITY))
            .execute(new BusinessQueryCatalog.Plan(CAPABILITY, arguments), this::credential))
            .isInstanceOfAny(BusinessQueryCatalog.InvalidPlan.class, MdsObjectType.InvalidIdentException.class);
        assertThat(issued).hasValue(0);
        server.verify();
    }

    @Test
    void unexposedCapabilityAndPlannerAuthorizationDenyBeforeCredentialAcquisition() {
        assertThatThrownBy(() -> assembly().exposedExecutor(Set.of("route.detail"))
            .execute(new BusinessQueryCatalog.Plan(CAPABILITY, Map.of("ident", "ROUTE.2")), this::credential))
            .isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> business().run("input", this::credential, List.of(), null, id -> {
            throw new MdsQueries.QueryDenied();
        })).isInstanceOf(MdsBusinessQuery.PermissionDenied.class);
        assertThat(issued).hasValue(0);
        assertThat(MdsCapabilityCatalog.STAGE_0_MCP_CAPABILITY_IDS).containsExactlyInAnyOrder("equipment.master",
                "flow.step.overview");
        server.verify();
    }

    @Test
    void deterministicPlannerUsesTheSamePlanAfterCapabilityAuthorization() {
        parent(List.of(Map.of("opeNo", "1", "stepIdent", "S.1")));
        batch(List.of("S.1"), List.of(Map.of("ident", "S.1", "stepName", "step")));
        var authorized = new AtomicInteger();
        var reply = business().run("input", this::credential, List.of(), null, id -> {
            assertThat(id).isEqualTo(CAPABILITY);
            assertThat(issued).hasValue(0);
            authorized.incrementAndGet();
        });
        assertThat(reply.answer()).contains("ROUTE.2", "步骤");
        assertThat(reply.data().capability()).isEqualTo(CAPABILITY);
        assertThat(authorized).hasValue(1);
        assertThat(issued).hasValue(1);
        server.verify();
    }

    @Test
    void globalScopeRejectsBeforeAuthorizationOrCredentials() {
        var business = new MdsBusinessQuery(new MdsQueries(http.build()),
                (catalog, message, history) -> ProposalFixtures.global(CAPABILITY, new MdsBusinessQuery.Page(0, 20)));
        assertThatThrownBy(() -> business.run("input", this::credential, List.of(), null,
                id -> fail("authorization must not run")))
            .isInstanceOf(MdsBusinessQuery.Notice.class)
            .satisfies(error -> assertThat(((MdsBusinessQuery.Notice) error).code()).isEqualTo("QUERY_SCOPE_DENIED"));
        assertThat(issued).hasValue(0);
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(ints = { 401, 403 })
    void parentHttpDenialStopsThePlan(int status) {
        parentResponse(withStatus(HttpStatusCode.valueOf(status)));
        assertThatThrownBy(this::execute).isInstanceOf(MdsQueries.QueryDenied.class);
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(ints = { 401, 403, 500 })
    void wrappedChildDenialOrBusinessErrorFailsTheWholeQuery(int code) {
        parent(List.of(Map.of("stepIdent", "S.1")));
        batchResponse(withSuccess(json.writeValueAsString(Map.of("code", code)), MediaType.APPLICATION_JSON));
        assertThatThrownBy(this::execute).isInstanceOfAny(MdsQueries.QueryDenied.class, IllegalStateException.class);
        server.verify();
    }

    @Test
    void emptyBatchPreservesReferencesAndMarksEveryReferencedOperationAsNotReturned() {
        parent(List.of(Map.of("opeNo", "1", "stepIdent", "S.1"), Map.of("opeNo", "2", "stepIdent", "S.1")));
        batch(List.of("S.1"), List.of());
        var detail = detail(execute());
        assertThat(detail.fields()).contains(new MdsDetailProjections.Field("未返回步骤操作数", "2"));
        assertThat(detail.sections().getFirst().rows())
            .allSatisfy(row -> assertThat(row).containsEntry("stepIdent", "S.1")
                .containsEntry("linkStatus", "未返回步骤")
                .containsEntry("state", ""));
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = { "wrongIdent", "missingIdent", "invalidOperations", "invalidOperationRow" })
    void invalidRoutePayloadFailsBeforeAnyStepRead(String shape) {
        var body = new HashMap<String, Object>();
        if (!shape.equals("missingIdent"))
            body.put("ident", shape.equals("wrongIdent") ? "OTHER.2" : "ROUTE.2");
        if (shape.equals("invalidOperations"))
            body.put("operationList", "invalid");
        if (shape.equals("invalidOperationRow"))
            body.put("operationList", List.of(7));
        parentResponse(response(body));
        assertThatThrownBy(this::execute).isInstanceOf(IllegalStateException.class);
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = { "object", "array" })
    void nonTextRouteStepReferencesCannotBecomeUnconfiguredOperations(String shape) {
        Object badReference = shape.equals("object") ? Map.of("ident", "S.1") : List.of("S.1");
        parent(List.of(Map.of("stepIdent", badReference)));
        assertThatThrownBy(this::execute).isInstanceOf(IllegalStateException.class);
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = { "{}", "7", "null" })
    void nonArrayStepPayloadFailsTheWholeQuery(String payload) {
        parent(List.of(Map.of("stepIdent", "S.1")));
        batchResponse(withSuccess("{\"code\":0,\"body\":" + payload + "}", MediaType.APPLICATION_JSON));
        assertThatThrownBy(this::execute).isInstanceOf(IllegalStateException.class);
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = { "scalar", "emptyObject", "numericIdent", "blankIdent", "nullRow" })
    void malformedStepRowsCannotSilentlyBecomeMissingReferences(String shape) {
        parent(List.of(Map.of("stepIdent", "S.1")));
        Object row = switch (shape) {
            case "scalar" -> 7;
            case "emptyObject" -> Map.of();
            case "numericIdent" -> Map.of("ident", 7);
            case "blankIdent" -> Map.of("ident", " ");
            default -> null;
        };
        batchResponse(response(java.util.Collections.singletonList(row)));
        assertThatThrownBy(this::execute).isInstanceOf(IllegalStateException.class);
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = { "beforeBatch", "afterBatch" })
    void bothStepsAndFinalAssemblyShareOneDeadline(String stage) {
        var now = new AtomicReference<>(Instant.EPOCH);
        var clock = new Clock() {
            public Instant instant() {
                return now.get();
            }

            public ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            public Clock withZone(ZoneId zone) {
                return this;
            }
        };
        var parentOk = response(Map.of("ident", "ROUTE.2", "operationList", List.of(Map.of("stepIdent", "S.1"))));
        parentResponse(request -> {
            if (stage.equals("beforeBatch"))
                now.set(Instant.EPOCH.plusSeconds(21));
            return parentOk.createResponse(request);
        });
        if (stage.equals("afterBatch")) {
            var batchOk = response(List.of(Map.of("ident", "S.1")));
            batchResponse(request -> {
                now.set(Instant.EPOCH.plusSeconds(21));
                return batchOk.createResponse(request);
            });
        }
        assertThatThrownBy(() -> execute(new MdsQueries(http.build(), false, Duration.ofSeconds(20), clock)))
            .isInstanceOf(BusinessQueryPlanExecutor.PlanDeadlineExceededException.class);
        server.verify();
    }

    private MdsBusinessQuery business() {
        return new MdsBusinessQuery(new MdsQueries(http.build()),
                (catalog, message, history) -> ProposalFixtures.targeted(CAPABILITY, Map.of("ident", "ROUTE.2")));
    }

    private MdsCapabilityCatalog.Assembly assembly() {
        return MdsCapabilityCatalog.assemble(new MdsQueries(http.build()));
    }

    private AgentQueryResult<?> execute() {
        return execute(new MdsQueries(http.build()));
    }

    private AgentQueryResult<?> execute(MdsQueries queries) {
        return MdsCapabilityCatalog.assemble(queries)
            .exposedExecutor(Set.of(CAPABILITY))
            .execute(new BusinessQueryCatalog.Plan(CAPABILITY, Map.of("ident", "ROUTE.2")), this::credential);
    }

    private static MdsDetailProjections.DetailOverview detail(AgentQueryResult<?> result) {
        return (MdsDetailProjections.DetailOverview) result.rows().getFirst();
    }

    private String credential() {
        issued.incrementAndGet();
        return "route-user-token";
    }

    private ResponseCreator response(Object body) {
        return withSuccess(json.writeValueAsString(Map.of("code", 0, "body", body)), MediaType.APPLICATION_JSON);
    }

    private void parent(List<? extends Map<String, ?>> operations) {
        parentResponse(response(Map.of("ident", "ROUTE.2", "routeId", "ROUTE", "version", "2", "description", "route",
                "curSetupState", "Deployed", "operationList", operations)));
    }

    private void parentResponse(ResponseCreator response) {
        server.expect(requestTo("http://mds.test/api/PC02/SvcGetObjectInfo"))
            .andExpect(header("Authorization", "Bearer route-user-token"))
            .andExpect(header("MPERM_OP_ID", "Route_Search"))
            .andExpect(content().json(json.writeValueAsString(Map.of("ident", "ROUTE.2", "productionDataFlag", false))))
            .andRespond(response);
    }

    private void batch(List<String> ids, Object rows) {
        server.expect(requestTo("http://mds.test/utility/flow/step/searchStepList"))
            .andExpect(header("Authorization", "Bearer route-user-token"))
            .andExpect(content().json(json.writeValueAsString(Map.of("idents", ids, "productionDataFlag", false))))
            .andRespond(response(rows));
    }

    private void batchResponse(ResponseCreator response) {
        server.expect(requestTo("http://mds.test/utility/flow/step/searchStepList"))
            .andExpect(header("Authorization", "Bearer route-user-token"))
            .andRespond(response);
    }

}
