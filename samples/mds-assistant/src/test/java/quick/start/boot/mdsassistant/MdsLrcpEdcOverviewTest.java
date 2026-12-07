package quick.start.boot.mdsassistant;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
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

class MdsLrcpEdcOverviewTest {

    private static final String CAPABILITY = "lrcp.edc.overview";

    private final RestClient.Builder http = RestClient.builder().baseUrl("http://mds.test");

    private final MockRestServiceServer server = MockRestServiceServer.bindTo(http).build();

    private final AtomicInteger issued = new AtomicInteger();

    private final ObjectMapper json = new ObjectMapper();

    @Test
    void followsOnlyReturnedTypedReferencesOnceAndPreservesSettingsAndBoundedPublicDetails() {
        var settings = IntStream.range(0, 51)
            .mapToObj(i -> Map.of("seqNo", i, "edcPlanIdent", "SHARED", "edcSpecIdent", "SHARED", "secret", "hidden"))
            .toList();
        parent(Map.of("ident", "LRCP", "defaultSetList", settings, "specialSetList",
                List.of(Map.of("eqpIdent", "EQ", "edcSpecIdent", "SPECIAL", "edcPlanIdent", "DO_NOT_FOLLOW"))));
        var items = IntStream.range(0, 51)
            .mapToObj(i -> Map.of("seqNo", i, "edcItemName", "ITEM" + i, "formulaIdent", "DO_NOT_FOLLOW", "secret",
                    "hidden"))
            .toList();
        object("EQ12", "EDC_Plan_Search", "SHARED", Map.of("ident", "SHARED", "dataItemList", items, "preEdcPlanIdent",
                "DO_NOT_FOLLOW", "fileLocation", "/private"));
        object("EQ13", "EDC_Specifications_Search", "SHARED",
                Map.of("ident", "SHARED", "specItemList", List.of(Map.of("edcItemName", "TEMPERATURE", "targetValue",
                        10, "specLowerLimit", 5, "specUpperLimit", 15, "secret", "hidden"))));
        object("EQ13", "EDC_Specifications_Search", "SPECIAL", Map.of("ident", "SPECIAL"));
        var data = execute();
        assertThat(data.total()).isOne();
        assertThat(data.capability()).isEqualTo(CAPABILITY);
        assertThat(data.source()).contains("/api/EQ10/", "/api/EQ12/", "/api/EQ13/");
        assertThat(data.displayMode()).isEqualTo("detail");
        var detail = detail(data);
        assertThat(detail.fields()).contains(new MdsDetailProjections.Field("EDC 关联对象总数", "3"),
                new MdsDetailProjections.Field("未找到关联对象数", "0"));
        assertThat(detail.sections().getFirst().totalCount()).isEqualTo(51);
        assertThat(detail.sections().getFirst().rows()).hasSize(50);
        assertThat(detail.sections()).anySatisfy(section -> {
            assertThat(section.title()).contains("EDC Plan SHARED", "量测数据项");
            assertThat(section.totalCount()).isEqualTo(51);
            assertThat(section.rows()).hasSize(50);
            assertThat(section.truncationNote()).contains("51");
        }).anySatisfy(section -> {
            assertThat(section.title()).contains("EDC Spec SHARED", "规格上下限");
            assertThat(section.rows().getFirst()).containsEntry("specLowerLimit", 5.0)
                .containsEntry("specUpperLimit", 15.0)
                .containsEntry("targetValue", 10.0);
        });
        assertThat(json.writeValueAsString(data)).doesNotContain("hidden", "/private", "fileLocation");
        assertThat(issued).hasValue(1);
        server.verify();
    }

    @ParameterizedTest
    @CsvSource({ "false,LRCP.0,LRCP", "true,LRCP.2,LRCP.2" })
    void preservesLrcpVersionRulesAndDoesNotInventUnconfiguredReferences(boolean versioned, String input,
            String returned) {
        expect("EQ10", "Logical_Recipe_Search", input, response(Map.of("ident", returned)));
        var result = execute(new MdsQueries(http.build(), versioned), input);
        assertThat(detail(result).ident()).isEqualTo(returned);
        assertThat(detail(result).fields()).contains(new MdsDetailProjections.Field("EDC 关联对象总数", "0"));
        assertThat(detail(result).sections()).hasSize(2);
        server.verify();
    }

    @Test
    void missingParentStopsBeforeAnyChildCall() {
        expect("EQ10", "Logical_Recipe_Search", "LRCP.0", missing("Logical Recipe", "LRCP.0"));
        assertThat(execute().rows()).isEmpty();
        server.verify();
    }

    @Test
    void exactMissingChildrenAreReportedWithoutLosingParentOrInventingData() {
        parent(Map.of("ident", "LRCP", "defaultSetList",
                List.of(Map.of("edcPlanIdent", "PLAN", "edcSpecIdent", "SPEC"))));
        expect("EQ12", "EDC_Plan_Search", "PLAN", missing("EDC Plan", "PLAN"));
        expect("EQ13", "EDC_Specifications_Search", "SPEC", missing("EDC Specifications", "SPEC"));
        var result = detail(execute());
        assertThat(result.fields()).contains(new MdsDetailProjections.Field("未找到关联对象数", "2"));
        assertThat(result.notices()).anyMatch(note -> note.contains("EDC Plan PLAN") && note.contains("未找到"))
            .anyMatch(note -> note.contains("EDC Spec SPEC") && note.contains("未找到"));
        server.verify();
    }

    @Test
    void exactlyTenTypedReferencesAreAllowedButDuplicatesAndBlankReferencesDoNotConsumeCalls() {
        var settings = IntStream.range(0, 5)
            .mapToObj(i -> Map.of("edcPlanIdent", "X" + i, "edcSpecIdent", "X" + i))
            .toList();
        parent(Map.of("ident", "LRCP", "defaultSetList", settings, "specialSetList",
                List.of(Map.of("edcSpecIdent", "X0"), Map.of("edcSpecIdent", "  "))));
        for (int i = 0; i < 5; i++)
            object("EQ12", "EDC_Plan_Search", "X" + i, Map.of("ident", "X" + i));
        for (int i = 0; i < 5; i++)
            object("EQ13", "EDC_Specifications_Search", "X" + i, Map.of("ident", "X" + i));
        assertThat(detail(execute()).fields()).contains(new MdsDetailProjections.Field("EDC 关联对象总数", "10"));
        server.verify();
    }

    @Test
    void elevenReferencesRejectBeforeAnyChildReadInsteadOfReturningASilentSubset() {
        parent(Map.of("ident", "LRCP", "defaultSetList",
                IntStream.range(0, 11).mapToObj(i -> Map.of("edcPlanIdent", "P" + i)).toList()));
        assertThatThrownBy(this::execute).isInstanceOf(IllegalStateException.class).hasMessageContaining("10");
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = { "bad.ident", "http://other", "../escape" })
    void validatesAllReferencesBeforeFirstChildRead(String badIdent) {
        parent(Map.of("ident", "LRCP", "defaultSetList", List.of(Map.of("edcPlanIdent", "VALID")), "specialSetList",
                List.of(Map.of("edcSpecIdent", badIdent))));
        assertThatThrownBy(this::execute).isInstanceOf(IllegalStateException.class);
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = { "defaultSetList", "specialSetList" })
    void malformedSettingsCannotSilentlyHideReferences(String collection) {
        parent(Map.of("ident", "LRCP", collection, "invalid"));
        assertThatThrownBy(this::execute).isInstanceOf(IllegalStateException.class);
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = { "{\"code\":403}", "{\"code\":400,\"message\":\"other error\"}",
            "{\"code\":0,\"body\":{\"ident\":\"OTHER\"}}", "{\"code\":0,\"body\":{}}" })
    void deniedErroneousOrMismatchedChildFailsTheWholeQueryAndStopsLaterReads(String response) {
        parent(Map.of("ident", "LRCP", "defaultSetList",
                List.of(Map.of("edcPlanIdent", "PLAN", "edcSpecIdent", "SPEC"))));
        expect("EQ12", "EDC_Plan_Search", "PLAN", withSuccess(response, MediaType.APPLICATION_JSON));
        assertThatThrownBy(this::execute).isInstanceOfAny(MdsQueries.QueryDenied.class, IllegalStateException.class);
        server.verify();
    }

    @ParameterizedTest
    @CsvSource({ "EQ12,EDC_Plan_Search,edcPlanIdent,dataItemList",
            "EQ13,EDC_Specifications_Search,edcSpecIdent,specItemList" })
    void malformedEdcItemsCannotBecomeSuccessfulEmptySections(String classId, String permission, String refKey,
            String collection) {
        for (Object shape : List.of("invalid", List.of(7))) {
            server.reset();
            parent(Map.of("ident", "LRCP", "defaultSetList", List.of(Map.of(refKey, "CHILD"))));
            object(classId, permission, "CHILD", Map.of("ident", "CHILD", collection, shape));
            assertThatThrownBy(this::execute).isInstanceOf(IllegalStateException.class);
            server.verify();
        }
    }

    @Test
    void plannerUsesTheSameFixedPlanAfterAuthorization() {
        parent(Map.of("ident", "LRCP", "specialSetList", List.of(Map.of("edcSpecIdent", "SPEC"))));
        object("EQ13", "EDC_Specifications_Search", "SPEC", Map.of("ident", "SPEC"));
        var business = new MdsBusinessQuery(new MdsQueries(http.build()),
                (catalog, message, history) -> ProposalFixtures.targeted(CAPABILITY, Map.of("ident", "LRCP")));
        var authorized = new AtomicInteger();
        var reply = business.run("input", this::credential, List.of(), null, id -> {
            assertThat(id).isEqualTo(CAPABILITY);
            assertThat(issued).hasValue(0);
            authorized.incrementAndGet();
        });
        assertThat(reply.data().capability()).isEqualTo(CAPABILITY);
        assertThat(reply.answer()).contains("LRCP", "EDC");
        assertThat(authorized).hasValue(1);
        assertThat(issued).hasValue(1);
        server.verify();
    }

    @Test
    void globalScopeRejectsBeforeAuthorizationOrCredentialAcquisition() {
        var business = new MdsBusinessQuery(new MdsQueries(http.build()),
                (catalog, message, history) -> ProposalFixtures.global(CAPABILITY, new MdsBusinessQuery.Page(0, 20)));
        assertThatThrownBy(() -> business.run("input", this::credential, List.of(), null,
                id -> fail("authorization must not run")))
            .isInstanceOf(MdsBusinessQuery.Notice.class)
            .satisfies(error -> assertThat(((MdsBusinessQuery.Notice) error).code()).isEqualTo("QUERY_SCOPE_DENIED"));
        assertThat(issued).hasValue(0);
        server.verify();
    }

    @Test
    void sharesOneDeadlineAcrossChildReadsWithoutResettingTheBudget() {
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
        parent(Map.of("ident", "LRCP", "defaultSetList",
                List.of(Map.of("edcPlanIdent", "PLAN", "edcSpecIdent", "SPEC"))));
        var ok = response(Map.of("ident", "PLAN"));
        expect("EQ12", "EDC_Plan_Search", "PLAN", request -> {
            now.set(Instant.EPOCH.plusSeconds(21));
            return ok.createResponse(request);
        });
        assertThatThrownBy(() -> execute(new MdsQueries(http.build(), false, Duration.ofSeconds(20), clock), "LRCP"))
            .isInstanceOf(BusinessQueryPlanExecutor.PlanDeadlineExceededException.class);
        server.verify();
    }

    @Test
    void rejectsInvalidUnknownOrUnexposedArgumentsBeforeIssuingCredentials() {
        var assembly = MdsCapabilityCatalog.assemble(new MdsQueries(http.build()));
        var executor = assembly.exposedExecutor(Set.of(CAPABILITY));
        for (var arguments : List.of(Map.<String, String>of(), Map.of("ident", "LRCP", "url", "other"),
                Map.of("ident", "LRCP.2"))) {
            assertThatThrownBy(
                    () -> executor.execute(new BusinessQueryCatalog.Plan(CAPABILITY, arguments), this::credential))
                .isInstanceOfAny(BusinessQueryCatalog.InvalidPlan.class, MdsObjectType.InvalidIdentException.class);
        }
        assertThatThrownBy(() -> assembly.exposedExecutor(Set.of("lrcp.detail"))
            .execute(new BusinessQueryCatalog.Plan(CAPABILITY, Map.of("ident", "LRCP")), this::credential))
            .isInstanceOf(RuntimeException.class);
        assertThat(issued).hasValue(0);
        assertThat(MdsCapabilityCatalog.STAGE_0_MCP_CAPABILITY_IDS).containsExactlyInAnyOrder("equipment.master",
                "flow.step.overview");
        server.verify();
    }

    @Test
    void plannerAuthorizationRejectsBeforeCredentialAndDownstreamAccess() {
        var business = new MdsBusinessQuery(new MdsQueries(http.build()),
                (catalog, message, history) -> ProposalFixtures.targeted(CAPABILITY, Map.of("ident", "LRCP")));
        assertThatThrownBy(() -> business.run("input", this::credential, List.of(), null, id -> {
            throw new MdsQueries.QueryDenied();
        })).isInstanceOf(MdsBusinessQuery.PermissionDenied.class);
        assertThat(issued).hasValue(0);
        server.verify();
    }

    private AgentQueryResult<?> execute() {
        return execute(new MdsQueries(http.build()), "LRCP");
    }

    private AgentQueryResult<?> execute(MdsQueries queries, String ident) {
        return MdsCapabilityCatalog.assemble(queries)
            .exposedExecutor(Set.of(CAPABILITY))
            .execute(new BusinessQueryCatalog.Plan(CAPABILITY, Map.of("ident", ident)), this::credential);
    }

    private static MdsDetailProjections.DetailOverview detail(AgentQueryResult<?> result) {
        return (MdsDetailProjections.DetailOverview) result.rows().getFirst();
    }

    private String credential() {
        issued.incrementAndGet();
        return "user-token";
    }

    private void parent(Map<String, ?> body) {
        object("EQ10", "Logical_Recipe_Search", "LRCP.0", body);
    }

    private void object(String classId, String permission, String ident, Map<String, ?> body) {
        expect(classId, permission, ident, response(body));
    }

    private ResponseCreator response(Map<String, ?> body) {
        return withSuccess(json.writeValueAsString(Map.of("code", 0, "body", body)), MediaType.APPLICATION_JSON);
    }

    private ResponseCreator missing(String type, String ident) {
        return withSuccess(
                json.writeValueAsString(Map.of("code", 400, "message", type + " [" + ident + "] does not exist")),
                MediaType.APPLICATION_JSON);
    }

    private void expect(String classId, String permission, String ident, ResponseCreator response) {
        server.expect(requestTo("http://mds.test/api/" + classId + "/SvcGetObjectInfo"))
            .andExpect(header("Authorization", "Bearer user-token"))
            .andExpect(header("MPERM_OP_ID", permission))
            .andExpect(content().json(json.writeValueAsString(Map.of("ident", ident, "productionDataFlag", false))))
            .andRespond(response);
    }

}
