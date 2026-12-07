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
import org.junit.jupiter.params.provider.CsvSource;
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

class MdsCpoConfiguredOverviewTest {

    private static final String CAPABILITY = "cpo.lrcp.edc.overview";

    private final RestClient.Builder http = RestClient.builder().baseUrl("http://mds.test");

    private final MockRestServiceServer server = MockRestServiceServer.bindTo(http).build();

    private final ObjectMapper json = new ObjectMapper();

    private final AtomicInteger issued = new AtomicInteger();

    @Test
    void followsOnlyCpoConfiguredTypedReferencesAndKeepsOriginalOperationsAndPublicDetails() {
        var operations = new ArrayList<Map<String, Object>>(IntStream.range(0, 50)
            .mapToObj(i -> Map.<String, Object>of("opeNo", String.valueOf(50 - i), "defaultLrcpIdentInProcess",
                    i == 0 ? " L " : "L.0", "defaultEdcPlanIdentInProcess", "SHARED", "routeIdent", "DO_NOT_FOLLOW.1",
                    "stepIdent", "DO_NOT_FOLLOW.2", "secret", "hidden"))
            .toList());
        operations.add(Map.of("opeNo", "last", "defaultEdcSpecIdentInProcess", "SHARED"));
        parent(operations);
        object("EQ10", "Logical_Recipe_Search", "L.0", Map.of("ident", "L", "defaultSetList",
                List.of(Map.of("edcPlanIdent", "DO_NOT_FOLLOW", "rcpIdent", "DO_NOT_FOLLOW")), "filePath", "/private"));
        var items = IntStream.range(0, 51)
            .mapToObj(i -> Map.of("edcItemName", "ITEM" + i, "formulaIdent", "DO_NOT_FOLLOW", "secret", "hidden"))
            .toList();
        object("EQ12", "EDC_Plan_Search", "SHARED", Map.of("ident", "SHARED", "dataItemList", items, "preEdcPlanIdent",
                "DO_NOT_FOLLOW", "filePath", "/private"));
        object("EQ13", "EDC_Specifications_Search", "SHARED", Map.of("ident", "SHARED", "specItemList",
                List.of(Map.of("edcItemName", "TEMP", "targetValue", 10, "specLowerLimit", 5, "specUpperLimit", 15))));
        var data = execute();
        var detail = detail(data);
        assertThat(data.capability()).isEqualTo(CAPABILITY);
        assertThat(data.displayMode()).isEqualTo("detail");
        assertThat(data.source()).contains("/utility/cpo-flow/searchDetail", "/api/EQ10/", "/api/EQ12/", "/api/EQ13/");
        assertThat(detail.ident()).isEqualTo("FLOW.2");
        assertThat(detail.fields()).contains(new MdsDetailProjections.Field("对应操作总数", "51"),
                new MdsDetailProjections.Field("配置关联对象总数", "3"), new MdsDetailProjections.Field("未找到关联对象数", "0"));
        var base = detail.sections().getFirst();
        assertThat(base.totalCount()).isEqualTo(51);
        assertThat(base.rows()).hasSize(50);
        assertThat(base.rows().getFirst()).containsEntry("operationNo", "50").containsEntry("logicalRecipe", " L ");
        assertThat(base.rows().get(49)).containsEntry("operationNo", "1");
        assertThat(base.truncationNote()).contains("51");
        assertThat(detail.sections()).anySatisfy(section -> {
            assertThat(section.title()).contains("EDC Plan SHARED", "量测数据项");
            assertThat(section.totalCount()).isEqualTo(51);
            assertThat(section.rows()).hasSize(50);
        }).anySatisfy(section -> {
            assertThat(section.title()).contains("EDC Spec SHARED", "规格上下限");
            assertThat(section.rows().getFirst()).containsEntry("targetValue", 10.0)
                .containsEntry("specLowerLimit", 5.0)
                .containsEntry("specUpperLimit", 15.0);
        }).anySatisfy(section -> assertThat(section.title()).contains("LRCP L.0", "主数据"));
        assertThat(json.writeValueAsString(data)).doesNotContain("hidden", "filePath", "/private");
        assertThat(issued).hasValue(1);
        server.verify();
    }

    @ParameterizedTest
    @CsvSource({ "false,L,L.0,L", "false,L.0,L.0,L", "true,L.2,L.2,L.2", "true,L,L.0,L.0" })
    void usesExistingRecipeVersionRules(boolean versioned, String reference, String queried, String returned) {
        parent(List.of(Map.of("defaultLrcpIdentInProcess", reference)));
        object("EQ10", "Logical_Recipe_Search", queried, Map.of("ident", returned));
        assertThat(detail(execute(new MdsQueries(http.build(), versioned))).fields())
            .contains(new MdsDetailProjections.Field("配置关联对象总数", "1"));
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = { "absent", "null", "empty", "blankReferences", "nullReferences" })
    void noConfiguredChildrenDoesNotCauseAnUnfilteredQuery(String shape) {
        var body = new HashMap<String, Object>(Map.of("ident", "FLOW.2"));
        switch (shape) {
            case "null" -> body.put("operationList", null);
            case "empty" -> body.put("operationList", List.of());
            case "blankReferences" -> body.put("operationList", List.of(Map.of("defaultLrcpIdentInProcess", " ",
                    "defaultEdcPlanIdentInProcess", "", "defaultEdcSpecIdentInProcess", " ")));
            case "nullReferences" -> {
                var op = new HashMap<String, Object>();
                op.put("defaultLrcpIdentInProcess", null);
                op.put("defaultEdcPlanIdentInProcess", null);
                op.put("defaultEdcSpecIdentInProcess", null);
                body.put("operationList", List.of(op));
            }
            default -> {
            }
        }
        parentResponse(response(body));
        assertThat(detail(execute()).fields()).contains(new MdsDetailProjections.Field("配置关联对象总数", "0"));
        server.verify();
    }

    @Test
    void emptyParentStopsWithoutChildReads() {
        parentResponse(response(Map.of()));
        assertThat(execute().rows()).isEmpty();
        server.verify();
    }

    @Test
    void exactMissingChildrenKeepEveryOriginalReferenceAndAnExplicitNotice() {
        parent(List.of(Map.of("opeNo", "1", "defaultLrcpIdentInProcess", "L", "defaultEdcPlanIdentInProcess", "PLAN",
                "defaultEdcSpecIdentInProcess", "SPEC")));
        expect("EQ10", "Logical_Recipe_Search", "L.0", missing("Logical Recipe", "L.0"));
        expect("EQ12", "EDC_Plan_Search", "PLAN", missing("EDC Plan", "PLAN"));
        expect("EQ13", "EDC_Specifications_Search", "SPEC", missing("EDC Specifications", "SPEC"));
        var detail = detail(execute());
        assertThat(detail.fields()).contains(new MdsDetailProjections.Field("配置关联对象总数", "3"),
                new MdsDetailProjections.Field("未找到关联对象数", "3"));
        assertThat(detail.notices()).hasSize(3)
            .anyMatch(s -> s.contains("LRCP L.0") && s.contains("未找到"))
            .anyMatch(s -> s.contains("EDC Plan PLAN"))
            .anyMatch(s -> s.contains("EDC Spec SPEC"));
        assertThat(detail.sections().getFirst().rows().getFirst()).containsEntry("logicalRecipe", "L")
            .containsEntry("edcPlan", "PLAN")
            .containsEntry("edcSpec", "SPEC");
        server.verify();
    }

    @Test
    void exactlyTenReferencesAreAllowedAndDuplicateReferencesConsumeNoExtraCalls() {
        var operations = new ArrayList<Map<String, Object>>(IntStream.range(0, 10)
            .mapToObj(i -> Map.<String, Object>of("defaultEdcPlanIdentInProcess", "P" + i))
            .toList());
        operations.add(Map.of("defaultEdcPlanIdentInProcess", " P0 "));
        parent(operations);
        IntStream.range(0, 10).forEach(i -> object("EQ12", "EDC_Plan_Search", "P" + i, Map.of("ident", "P" + i)));
        assertThat(detail(execute()).fields()).contains(new MdsDetailProjections.Field("配置关联对象总数", "10"));
        server.verify();
    }

    @Test
    void elevenReferencesAcrossTypesRejectBeforeReadingAnyChild() {
        var operations = new ArrayList<Map<String, Object>>(IntStream.range(0, 9)
            .mapToObj(i -> Map.<String, Object>of("defaultEdcPlanIdentInProcess", "P" + i))
            .toList());
        operations.add(Map.of("defaultLrcpIdentInProcess", "L", "defaultEdcSpecIdentInProcess", "SPEC"));
        parent(operations);
        assertThatThrownBy(this::execute).isInstanceOf(IllegalStateException.class).hasMessageContaining("10");
        server.verify();
    }

    @ParameterizedTest
    @CsvSource({ "defaultLrcpIdentInProcess,L.2", "defaultLrcpIdentInProcess,http://other",
            "defaultEdcPlanIdentInProcess,bad.ident", "defaultEdcSpecIdentInProcess,../escape" })
    void validatesTheCompleteReferenceSetBeforeAnyChildRead(String key, String invalid) {
        parent(List.of(Map.of("defaultLrcpIdentInProcess", "VALID"), Map.of(key, invalid)));
        assertThatThrownBy(this::execute).isInstanceOf(IllegalStateException.class);
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = { "wrongIdent", "missingIdentWithOperations", "objectOperations", "scalarRow", "nullRow",
            "arrayRow" })
    void malformedCpoCannotSilentlyBecomeAnEmptyOrUnconfiguredResult(String shape) {
        var body = new HashMap<String, Object>();
        if (!shape.equals("missingIdentWithOperations"))
            body.put("ident", shape.equals("wrongIdent") ? "OTHER.2" : "FLOW.2");
        Object operations = switch (shape) {
            case "objectOperations" -> Map.of();
            case "scalarRow" -> List.of(7);
            case "nullRow" -> java.util.Collections.singletonList(null);
            case "arrayRow" -> List.of(List.of());
            default -> List.of(Map.of("defaultLrcpIdentInProcess", "L"));
        };
        body.put("operationList", operations);
        parentResponse(response(body));
        assertThatThrownBy(this::execute).isInstanceOf(IllegalStateException.class);
        server.verify();
    }

    @ParameterizedTest
    @CsvSource({ "defaultLrcpIdentInProcess,{}", "defaultLrcpIdentInProcess,7", "defaultEdcPlanIdentInProcess,[]",
            "defaultEdcPlanIdentInProcess,7", "defaultEdcSpecIdentInProcess,{}", "defaultEdcSpecIdentInProcess,true" })
    void nonStringConfigurationCannotDisappearAsAnEmptyReference(String key, String raw) {
        parentResponse(withSuccess(
                "{\"code\":0,\"body\":{\"ident\":\"FLOW.2\",\"operationList\":[{\"" + key + "\":" + raw + "}]}}",
                MediaType.APPLICATION_JSON));
        assertThatThrownBy(this::execute).isInstanceOf(IllegalStateException.class);
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = { "[]", "7", "null" })
    void nonObjectParentCannotBecomeASuccessfulEmptyResult(String body) {
        parentResponse(withSuccess("{\"code\":0,\"body\":" + body + "}", MediaType.APPLICATION_JSON));
        assertThatThrownBy(this::execute).isInstanceOf(IllegalStateException.class);
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(ints = { 401, 403 })
    void deniedParentDoesNotReadChildren(int code) {
        parentResponse(withStatus(HttpStatusCode.valueOf(code)));
        assertThatThrownBy(this::execute).isInstanceOf(MdsQueries.QueryDenied.class);
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = { "{\"code\":403}", "{\"code\":401}", "{\"code\":400,\"message\":\"other error\"}",
            "{\"code\":0,\"body\":[]}", "{\"code\":0,\"body\":{\"ident\":\"OTHER\"}}" })
    void failedChildStopsTheWholeQueryBeforeLaterChildren(String payload) {
        parent(List.of(Map.of("defaultEdcPlanIdentInProcess", "PLAN", "defaultEdcSpecIdentInProcess", "SPEC")));
        expect("EQ12", "EDC_Plan_Search", "PLAN", withSuccess(payload, MediaType.APPLICATION_JSON));
        assertThatThrownBy(this::execute).isInstanceOfAny(MdsQueries.QueryDenied.class, IllegalStateException.class);
        server.verify();
    }

    @ParameterizedTest
    @CsvSource({ "defaultLrcpIdentInProcess,EQ10,Logical_Recipe_Search,L,L.0,L,defaultSetList",
            "defaultEdcPlanIdentInProcess,EQ12,EDC_Plan_Search,PLAN,PLAN,PLAN,dataItemList",
            "defaultEdcSpecIdentInProcess,EQ13,EDC_Specifications_Search,SPEC,SPEC,SPEC,specItemList" })
    void malformedChildTablesFailRatherThanProduceAnEmptySection(String key, String classId, String permission,
            String reference, String queried, String returned, String collection) {
        parent(List.of(Map.of(key, reference)));
        object(classId, permission, queried, Map.of("ident", returned, collection, Map.of()));
        assertThatThrownBy(this::execute).isInstanceOf(IllegalStateException.class);
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = { "afterParent", "afterFirstChild", "afterLastChild" })
    void theParentEveryChildAndAssemblyShareOneDeadline(String stage) {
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
        var parent = response(Map.of("ident", "FLOW.2", "operationList",
                List.of(Map.of("defaultEdcPlanIdentInProcess", "PLAN", "defaultEdcSpecIdentInProcess", "SPEC"))));
        parentResponse(request -> {
            if (stage.equals("afterParent"))
                now.set(Instant.EPOCH.plusSeconds(21));
            return parent.createResponse(request);
        });
        if (!stage.equals("afterParent")) {
            var first = response(Map.of("ident", "PLAN"));
            expect("EQ12", "EDC_Plan_Search", "PLAN", request -> {
                if (stage.equals("afterFirstChild"))
                    now.set(Instant.EPOCH.plusSeconds(21));
                return first.createResponse(request);
            });
            if (stage.equals("afterLastChild")) {
                var last = response(Map.of("ident", "SPEC"));
                expect("EQ13", "EDC_Specifications_Search", "SPEC", request -> {
                    now.set(Instant.EPOCH.plusSeconds(21));
                    return last.createResponse(request);
                });
            }
        }
        assertThatThrownBy(() -> execute(new MdsQueries(http.build(), false, Duration.ofSeconds(20), clock)))
            .isInstanceOf(BusinessQueryPlanExecutor.PlanDeadlineExceededException.class);
        server.verify();
    }

    @Test
    void plannerUsesTheSameRegisteredPlanAfterAuthorization() {
        parent(List.of(Map.of("defaultEdcPlanIdentInProcess", "PLAN")));
        object("EQ12", "EDC_Plan_Search", "PLAN", Map.of("ident", "PLAN"));
        var authorized = new AtomicInteger();
        var reply = business().run("input", this::credential, List.of(), null, id -> {
            assertThat(id).isEqualTo(CAPABILITY);
            assertThat(issued).hasValue(0);
            authorized.incrementAndGet();
        });
        assertThat(reply.data().capability()).isEqualTo(CAPABILITY);
        assertThat(reply.answer()).contains("FLOW.2");
        assertThat(authorized).hasValue(1);
        assertThat(issued).hasValue(1);
        server.verify();
    }

    @Test
    void authorizationScopeAndUnexposedCapabilityRejectBeforeCredentialAcquisition() {
        assertThatThrownBy(() -> business().run("input", this::credential, List.of(), null, id -> {
            throw new MdsQueries.QueryDenied();
        })).isInstanceOf(MdsBusinessQuery.PermissionDenied.class);
        var global = new MdsBusinessQuery(new MdsQueries(http.build()),
                (catalog, message, history) -> ProposalFixtures.global(CAPABILITY, new MdsBusinessQuery.Page(0, 20)));
        assertThatThrownBy(
                () -> global.run("input", this::credential, List.of(), null, id -> fail("authorization must not run")))
            .isInstanceOf(MdsBusinessQuery.Notice.class)
            .satisfies(error -> assertThat(((MdsBusinessQuery.Notice) error).code()).isEqualTo("QUERY_SCOPE_DENIED"));
        assertThatThrownBy(() -> MdsCapabilityCatalog.assemble(new MdsQueries(http.build()))
            .exposedExecutor(Set.of("cpo.flow.detail"))
            .execute(new BusinessQueryCatalog.Plan(CAPABILITY, Map.of("ident", "FLOW.2")), this::credential))
            .isInstanceOf(RuntimeException.class);
        assertThat(issued).hasValue(0);
        assertThat(MdsCapabilityCatalog.STAGE_0_MCP_CAPABILITY_IDS).containsExactlyInAnyOrder("equipment.master",
                "flow.step.overview");
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = { "missing", "unknown", "noVersion", "badVersion" })
    void invalidParametersRejectBeforeCredentialAcquisition(String shape) {
        Map<String, String> arguments = switch (shape) {
            case "missing" -> Map.of();
            case "unknown" -> Map.of("ident", "FLOW.2", "url", "other");
            case "noVersion" -> Map.of("ident", "FLOW");
            default -> Map.of("ident", "FLOW.x");
        };
        assertThatThrownBy(() -> MdsCapabilityCatalog.assemble(new MdsQueries(http.build()))
            .exposedExecutor(Set.of(CAPABILITY))
            .execute(new BusinessQueryCatalog.Plan(CAPABILITY, arguments), this::credential))
            .isInstanceOfAny(BusinessQueryCatalog.InvalidPlan.class, MdsObjectType.InvalidIdentException.class);
        assertThat(issued).hasValue(0);
        server.verify();
    }

    private MdsBusinessQuery business() {
        return new MdsBusinessQuery(new MdsQueries(http.build()),
                (catalog, message, history) -> ProposalFixtures.targeted(CAPABILITY, Map.of("ident", "FLOW.2")));
    }

    private AgentQueryResult<?> execute() {
        return execute(new MdsQueries(http.build()));
    }

    private AgentQueryResult<?> execute(MdsQueries queries) {
        return MdsCapabilityCatalog.assemble(queries)
            .exposedExecutor(Set.of(CAPABILITY))
            .execute(new BusinessQueryCatalog.Plan(CAPABILITY, Map.of("ident", "FLOW.2")), this::credential);
    }

    private static MdsDetailProjections.DetailOverview detail(AgentQueryResult<?> data) {
        return (MdsDetailProjections.DetailOverview) data.rows().getFirst();
    }

    private String credential() {
        issued.incrementAndGet();
        return "cpo-user-token";
    }

    private ResponseCreator response(Object body) {
        return withSuccess(json.writeValueAsString(Map.of("code", 0, "body", body)), MediaType.APPLICATION_JSON);
    }

    private void parent(List<? extends Map<String, ?>> operations) {
        parentResponse(
                response(Map.of("ident", "FLOW.2", "processId", "FLOW", "version", "2", "operationList", operations)));
    }

    private void parentResponse(ResponseCreator response) {
        server.expect(requestTo("http://mds.test/utility/cpo-flow/searchDetail"))
            .andExpect(header("Authorization", "Bearer cpo-user-token"))
            .andExpect(content().json(json.writeValueAsString(Map.of("ident", "FLOW.2"))))
            .andRespond(response);
    }

    private void object(String classId, String permission, String ident, Map<String, ?> body) {
        expect(classId, permission, ident, response(body));
    }

    private void expect(String classId, String permission, String ident, ResponseCreator response) {
        server.expect(requestTo("http://mds.test/api/" + classId + "/SvcGetObjectInfo"))
            .andExpect(header("Authorization", "Bearer cpo-user-token"))
            .andExpect(header("MPERM_OP_ID", permission))
            .andExpect(content().json(json.writeValueAsString(Map.of("ident", ident, "productionDataFlag", false))))
            .andRespond(response);
    }

    private ResponseCreator missing(String type, String ident) {
        return withSuccess(
                json.writeValueAsString(Map.of("code", 400, "message", type + " [" + ident + "] does not exist")),
                MediaType.APPLICATION_JSON);
    }

}
