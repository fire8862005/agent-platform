package quick.start.boot.mdsassistant;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import quick.start.boot.agentplatform.core.BusinessQueryCatalog.Plan;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class MdsObjectDetailsTest {

    private final RestClient.Builder http = RestClient.builder().baseUrl("http://mds.test");

    private final MockRestServiceServer server = MockRestServiceServer.bindTo(http).build();

    private final AtomicInteger issued = new AtomicInteger();

    @Test
    void routeDetailUsesExactTargetPermissionAndBoundedProjectionWithoutFollowingReferences() {
        var operations = IntStream.range(0, 51)
            .mapToObj(i -> Map.of("opeNo", String.valueOf(i), "stepIdent", "STEP.1", "defaultLrcpIdent", "LRCP.0",
                    "defaultEdcPlanIdent", "PLAN", "defaultEdcSpecIdent", "SPEC", "secret", "hidden"))
            .toList();
        expect("PC02", "Route_Search", "ROUTE.1", Map.of("ident", "ROUTE.1", "routeId", "ROUTE", "version", "1",
                "description", "route", "curSetupState", "Deployed", "operationList", operations));
        var data = execute("route.detail", "ROUTE.1", false);
        assertThat(data.total()).isEqualTo(1);
        assertThat(data.source()).isEqualTo("/api/PC02/SvcGetObjectInfo");
        var detail = detail(data);
        assertThat(detail.ident()).isEqualTo("ROUTE.1");
        assertThat(detail.fields()).contains(new MdsDetailProjections.Field("版本", "1"),
                new MdsDetailProjections.Field("操作总数", "51"));
        assertThat(detail.sections()).singleElement().satisfies(section -> {
            assertThat(section.totalCount()).isEqualTo(51);
            assertThat(section.rows()).hasSize(50);
            assertThat(section.truncationNote()).contains("51");
            assertThat(section.rows().getFirst()).containsEntry("stepIdent", "STEP.1")
                .containsEntry("logicalRecipe", "LRCP.0")
                .containsEntry("edcPlan", "PLAN")
                .containsEntry("edcSpec", "SPEC")
                .doesNotContainKey("secret");
        });
        assertThat(issued).hasValue(1);
        server.verify();
    }

    @ParameterizedTest
    @CsvSource({ "RCP,Default.RCP.0,false", "Fab.RCP,Fab.RCP.0,false", "Fab.RCP.0,Fab.RCP.0,false",
            "RCP,Default.RCP.0,true", "Fab.RCP.3,Fab.RCP.3,true" })
    void recipeDetailUsesNamespaceVersionAndOnlyPublicFields(String input, String queryIdent, boolean versioned) {
        var parts = queryIdent.split("\\.");
        var equipment = IntStream.range(0, 51).mapToObj(i -> Map.of("eqpIdent", "EQ" + i, "secret", "hidden")).toList();
        expect("EQ11", "Machine_Recipe_Search", queryIdent,
                Map.of("ident", versioned ? queryIdent : parts[1], "rcpNameSpace", parts[0], "rcpId", parts[1],
                        "version", parts[2], "description", "recipe", "eqpList", equipment, "fileLocation",
                        "/private/recipe", "userGroupList", List.of(Map.of("name", "private"))));
        var data = execute("recipe.detail", input, versioned);
        assertThat(data.source()).isEqualTo("/api/EQ11/SvcGetObjectInfo");
        var detail = detail(data);
        assertThat(detail.ident()).isEqualTo(queryIdent);
        assertThat(detail.fields()).contains(new MdsDetailProjections.Field("命名空间", parts[0]),
                new MdsDetailProjections.Field("版本", parts[2]), new MdsDetailProjections.Field("设备总数", "51"));
        assertThat(detail.sections()).singleElement().satisfies(section -> {
            assertThat(section.totalCount()).isEqualTo(51);
            assertThat(section.rows()).hasSize(50);
            assertThat(section.rows().getFirst()).containsOnlyKeys("eqpIdent").containsEntry("eqpIdent", "EQ0");
            assertThat(section.truncationNote()).contains("51");
        });
        assertThat(new ObjectMapper().writeValueAsString(data)).doesNotContain("private", "hidden", "userGroupList");
        server.verify();
    }

    @ParameterizedTest
    @CsvSource({ "route.detail,ROUTE", "recipe.detail,RCP.1", "recipe.detail,Fab.RCP.2" })
    void invalidDomainTargetsRejectBeforeCredentialsAndHttp(String capability, String ident) {
        var executor = assembly(false).exposedExecutor(Set.of(capability));
        assertThatThrownBy(() -> executor.execute(new Plan(capability, Map.of("ident", ident)), this::credential))
            .isInstanceOfAny(MdsObjectType.InvalidIdentException.class,
                    quick.start.boot.agentplatform.core.BusinessQueryCatalog.InvalidPlan.class);
        assertThat(issued).hasValue(0);
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = { "route.detail", "recipe.detail" })
    void missingTargetUnknownFieldsAndUnauthorizedCapabilitiesHaveNoSideEffects(String capability) {
        var queries = new MdsQueries(http.build());
        for (var arguments : List.of(Map.<String, String>of(), Map.of("ident", "X.1", "url", "http://other"))) {
            var business = new MdsBusinessQuery(queries,
                    (catalog, message, history) -> ProposalFixtures.targeted(capability, arguments));
            assertThatThrownBy(() -> business.run("input", this::credential, List.of(), null,
                    id -> fail("authorization must not run")))
                .isInstanceOf(MdsBusinessQuery.Notice.class);
        }
        var ident = capability.equals("route.detail") ? "ROUTE.1" : "RCP";
        var business = new MdsBusinessQuery(queries,
                (catalog, message, history) -> ProposalFixtures.targeted(capability, Map.of("ident", ident)));
        assertThatThrownBy(() -> business.run("input", this::credential, List.of(), null, id -> {
            throw new SecurityException("not granted");
        })).isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> MdsCapabilityCatalog.assemble(queries)
            .exposedExecutor(MdsCapabilityCatalog.STAGE_0_MCP_CAPABILITY_IDS)
            .execute(new Plan(capability, Map.of("ident", ident)), this::credential))
            .isInstanceOf(quick.start.boot.agentplatform.core.BusinessQueryCatalog.InvalidPlan.class);
        assertThat(issued).hasValue(0);
        server.verify();
    }

    @ParameterizedTest
    @CsvSource({ "route.detail,PC02,ROUTE.1", "recipe.detail,EQ11,Default.RCP.0" })
    void permissionDeniedNeverBecomesAnEmptyResult(String capability, String classId, String ident) {
        server.expect(requestTo("http://mds.test/api/" + classId + "/SvcGetObjectInfo"))
            .andRespond(withStatus(HttpStatus.FORBIDDEN));
        var business = new MdsBusinessQuery(new MdsQueries(http.build()),
                (catalog, message, history) -> ProposalFixtures.targeted(capability, Map.of("ident", ident)));
        assertThatThrownBy(() -> business.run("input", this::credential, List.of(), null, id -> {
        })).isInstanceOf(MdsBusinessQuery.PermissionDenied.class);
        assertThat(issued).hasValue(1);
        server.verify();
    }

    @ParameterizedTest
    @CsvSource({ "route.detail,PC02,Route,ROUTE.1", "recipe.detail,EQ11,Machine Recipe,Default.RCP.0" })
    void exactNotFoundIsTheOnlyEmptyResult(String capability, String classId, String type, String ident) {
        server.expect(requestTo("http://mds.test/api/" + classId + "/SvcGetObjectInfo"))
            .andRespond(withSuccess(
                    new ObjectMapper()
                        .writeValueAsString(Map.of("code", 400, "message", type + " [" + ident + "] does not exist")),
                    MediaType.APPLICATION_JSON));
        assertThat(execute(capability, ident, false).rows()).isEmpty();
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = { "rcpNameSpace", "rcpId", "version" })
    void sameNamedRecipeWithDifferentIdentityFailsClosed(String field) {
        var body = new java.util.HashMap<String, Object>(
                Map.of("ident", "RCP", "rcpNameSpace", "Fab", "rcpId", "RCP", "version", "0"));
        body.put(field, "other");
        expect("EQ11", "Machine_Recipe_Search", "Fab.RCP.0", body);
        assertThatThrownBy(() -> execute("recipe.detail", "Fab.RCP.0", false))
            .isInstanceOf(IllegalStateException.class);
        server.verify();
    }

    @ParameterizedTest
    @CsvSource({ "route.detail,PC02,ROUTE.1,operationList", "recipe.detail,EQ11,Default.RCP.0,eqpList" })
    void malformedChildCollectionFailsClosed(String capability, String classId, String ident, String collection) {
        var body = new java.util.HashMap<String, Object>(Map.of("ident", ident, "rcpNameSpace", "Default", "rcpId",
                "RCP", "version", "0", collection, "invalid"));
        server.expect(requestTo("http://mds.test/api/" + classId + "/SvcGetObjectInfo"))
            .andRespond(withSuccess(new ObjectMapper().writeValueAsString(Map.of("code", 0, "body", body)),
                    MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> execute(capability, ident, true)).isInstanceOf(IllegalStateException.class);
        server.verify();
    }

    @ParameterizedTest
    @CsvSource({ "route.detail,PC02,ROUTE.1,operationList", "recipe.detail,EQ11,Default.RCP.0,eqpList" })
    void absentNullAndEmptyCollectionsRemainEmptyAndMalformedRowsReject(String capability, String classId, String ident,
            String collection) {
        for (String shape : List.of("absent", "null", "empty", "badRow")) {
            server.reset();
            var body = new java.util.HashMap<String, Object>(
                    Map.of("ident", ident, "rcpNameSpace", "Default", "rcpId", "RCP", "version", "0"));
            switch (shape) {
                case "null" -> body.put(collection, null);
                case "empty" -> body.put(collection, List.of());
                case "badRow" -> body.put(collection, List.of(7));
                default -> {
                }
            }
            server.expect(requestTo("http://mds.test/api/" + classId + "/SvcGetObjectInfo"))
                .andRespond(withSuccess(new ObjectMapper().writeValueAsString(Map.of("code", 0, "body", body)),
                        MediaType.APPLICATION_JSON));
            if (shape.equals("badRow")) {
                assertThatThrownBy(() -> execute(capability, ident, true)).isInstanceOf(IllegalStateException.class);
            }
            else {
                var section = detail(execute(capability, ident, true)).sections().getFirst();
                assertThat(section.rows()).isEmpty();
                assertThat(section.totalCount()).isZero();
                assertThat(section.truncationNote()).isEmpty();
            }
            server.verify();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = { "route.detail", "recipe.detail" })
    void globalScopeCannotExecuteTheNewTargetedCapabilities(String capability) {
        var business = new MdsBusinessQuery(new MdsQueries(http.build()),
                (catalog, message, history) -> ProposalFixtures.global(capability, new MdsBusinessQuery.Page(0, 20)));
        assertThatThrownBy(() -> business.run("input", this::credential, List.of(), null,
                id -> fail("authorization must not run")))
            .isInstanceOf(MdsBusinessQuery.Notice.class)
            .satisfies(error -> assertThat(((MdsBusinessQuery.Notice) error).code()).isEqualTo("QUERY_SCOPE_DENIED"));
        assertThat(issued).hasValue(0);
        server.verify();
    }

    @ParameterizedTest
    @CsvSource({ "route.detail,PC02,ROUTE.1", "recipe.detail,EQ11,Default.RCP.0" })
    void wrappedDeniedErrorsMalformedAndMismatchedObjectsFailClosed(String capability, String classId, String ident) {
        for (String response : List.of("{\"code\":403}", "{\"code\":400,\"message\":\"other\"}",
                "{\"code\":0,\"body\":[]}", "{\"code\":0,\"body\":{}}",
                "{\"code\":0,\"body\":{\"ident\":\"OTHER\"}}")) {
            server.reset();
            server.expect(requestTo("http://mds.test/api/" + classId + "/SvcGetObjectInfo"))
                .andRespond(withSuccess(response, MediaType.APPLICATION_JSON));
            assertThatThrownBy(() -> execute(capability, ident, false)).isInstanceOfAny(MdsQueries.QueryDenied.class,
                    IllegalStateException.class);
            server.verify();
        }
    }

    private MdsCapabilityCatalog.Assembly assembly(boolean versioned) {
        return MdsCapabilityCatalog.assemble(new MdsQueries(http.build(), versioned));
    }

    private quick.start.boot.agentplatform.core.AgentQueryResult<?> execute(String capability, String ident,
            boolean versioned) {
        var result = assembly(versioned).exposedExecutor(Set.of(capability))
            .execute(new Plan(capability, Map.of("ident", ident)), this::credential);
        assertThat(result.capability()).isEqualTo(capability);
        assertThat(result.displayMode()).isEqualTo("detail");
        return result;
    }

    private static MdsDetailProjections.DetailOverview detail(
            quick.start.boot.agentplatform.core.AgentQueryResult<?> result) {
        return (MdsDetailProjections.DetailOverview) result.rows().getFirst();
    }

    private String credential() {
        issued.incrementAndGet();
        return "user-mds-token";
    }

    private void expect(String classId, String permission, String ident, Map<String, ?> body) {
        server.expect(requestTo("http://mds.test/api/" + classId + "/SvcGetObjectInfo"))
            .andExpect(header("Authorization", "Bearer user-mds-token"))
            .andExpect(header("MPERM_OP_ID", permission))
            .andExpect(content()
                .json(new ObjectMapper().writeValueAsString(Map.of("ident", ident, "productionDataFlag", false))))
            .andRespond(withSuccess(new ObjectMapper().writeValueAsString(Map.of("code", 0, "body", body)),
                    MediaType.APPLICATION_JSON));
    }

}
