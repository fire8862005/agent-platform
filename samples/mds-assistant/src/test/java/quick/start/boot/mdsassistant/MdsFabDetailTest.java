package quick.start.boot.mdsassistant;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.web.client.RestClient;
import quick.start.boot.agentplatform.core.AgentQueryResult;
import quick.start.boot.agentplatform.core.BusinessQueryCatalog;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class MdsFabDetailTest {

    private static final String CAPABILITY = "fab.detail";

    private static final String IDENT = "FAB_A";

    private final RestClient.Builder http = RestClient.builder().baseUrl("http://mds.test");

    private final MockRestServiceServer server = MockRestServiceServer.bindTo(http).build();

    private final AtomicInteger issued = new AtomicInteger();

    private final ObjectMapper json = new ObjectMapper();

    @Test
    void exactFabUsesItsOwnPermissionAndOnlyProjectsPublicMasterFields() {
        var body = master();
        body.putAll(Map.of("prefixVal", "F", "description", "晶圆厂", "curSetupState", "Deployed", "ownerIdent",
                "secret-owner", "permission", Map.of("read", "secret-role"), "cdaList",
                List.of(Map.of("value", "secret-cda")), "classLog", Map.of("operator", "secret-user"), "areaList",
                List.of(Map.of("ident", "secret-area")), "snapshot", "secret-snapshot"));
        expect(IDENT, envelope(body));
        var result = execute(Map.of("ident", "  " + IDENT + "  "));
        assertThat(result.total()).isEqualTo(1);
        assertThat(result.source()).isEqualTo("/api/FA01/SvcGetObjectInfo");
        assertThat(result.capability()).isEqualTo(CAPABILITY);
        assertThat(result.displayMode()).isEqualTo("detail");
        var detail = detail(result);
        assertThat(detail.ident()).isEqualTo(IDENT);
        assertThat(detail.fields()).containsExactly(new MdsDetailProjections.Field("工厂 ID", IDENT),
                new MdsDetailProjections.Field("前导字符", "F"), new MdsDetailProjections.Field("描述", "晶圆厂"),
                new MdsDetailProjections.Field("主数据部署状态", "Deployed"));
        assertThat(detail.sections()).isEmpty();
        assertThat(detail.notices()).isEmpty();
        assertThat(json.writeValueAsString(result)).doesNotContain("secret-", "ownerIdent", "permission", "cdaList",
                "classLog", "snapshot");
        assertThat(issued).hasValue(1);
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void fabRemainsUnversionedWhenRecipeVersionControlChanges(boolean versioned) {
        expect(IDENT, envelope(master()));
        var result = MdsCapabilityCatalog.assemble(new MdsQueries(http.build(), versioned))
            .exposedExecutor(Set.of(CAPABILITY))
            .execute(new BusinessQueryCatalog.Plan(CAPABILITY, Map.of("ident", IDENT)), this::credential);
        assertThat(detail(result).ident()).isEqualTo(IDENT);
        server.verify();
    }

    @Test
    void exactMissingFabIsEmptyAndItsSummaryDoesNotClaimItWasFound() {
        expect(IDENT, response(Map.of("code", 400, "message", "Fab [" + IDENT + "] does not exist")));
        var reply = business().run("input", this::credential, List.of(), null, id -> {
        });
        assertThat(reply.data().total()).isZero();
        assertThat(reply.data().rows()).isEmpty();
        assertThat(reply.data().source()).isEqualTo("/api/FA01/SvcGetObjectInfo");
        assertThat(reply.answer()).contains("未返回匹配记录").doesNotContain("找到工厂", "已找到");
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = { "missing", "null", "empty", "different", "number", "boolean", "array", "object" })
    void malformedOrForeignIdentFailsClosed(String kind) {
        var body = master();
        set(body, "ident", kind);
        expect(IDENT, envelope(body));
        assertThatThrownBy(() -> execute(Map.of("ident", IDENT))).isInstanceOf(IllegalStateException.class);
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = { "missing", "null", "empty", "different", "number", "boolean", "array", "object" })
    void malformedOrForeignFabIdFailsClosed(String kind) {
        var body = master();
        set(body, "fabId", kind);
        expect(IDENT, envelope(body));
        assertThatThrownBy(() -> execute(Map.of("ident", IDENT))).isInstanceOf(IllegalStateException.class);
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = { "ident", "fabId" })
    void numericIdentityIsRejectedEvenWhenTextMatchesTheRequestedId(String field) {
        var body = new LinkedHashMap<String, Object>(Map.of("ident", "42", "fabId", "42"));
        body.put(field, 42);
        expect("42", envelope(body));
        assertThatThrownBy(() -> execute(Map.of("ident", "42"))).isInstanceOf(IllegalStateException.class);
        server.verify();
    }

    @ParameterizedTest
    @MethodSource("optionalTextCases")
    void optionalTextMayBeAbsentNullOrEmptyButCannotCoerceStructuredValues(String field, String kind) {
        var body = master();
        set(body, field, kind);
        expect(IDENT, envelope(body));
        if (List.of("missing", "null", "empty").contains(kind)) {
            var result = execute(Map.of("ident", IDENT));
            assertThat(
                    detail(result).fields().stream().filter(f -> List.of("前导字符", "描述", "主数据部署状态").contains(f.label())))
                .allSatisfy(f -> assertThat(f.value()).isEmpty());
        }
        else {
            assertThatThrownBy(() -> execute(Map.of("ident", IDENT))).isInstanceOf(IllegalStateException.class);
        }
        server.verify();
    }

    static Stream<Arguments> optionalTextCases() {
        return Stream.of("prefixVal", "description", "curSetupState")
            .flatMap(field -> Stream.of("missing", "null", "empty", "number", "boolean", "array", "object")
                .map(kind -> Arguments.of(field, kind)));
    }

    @ParameterizedTest
    @ValueSource(strings = { "null-body", "array-body", "string-body", "business-error", "other-not-found",
            "wrong-type-not-found", "no-code" })
    void malformedEnvelopeAndOtherBusinessErrorsNeverBecomeEmpty(String kind) {
        var data = new LinkedHashMap<String, Object>();
        data.put("code", 0);
        switch (kind) {
            case "null-body" -> data.put("body", null);
            case "array-body" -> data.put("body", List.of());
            case "string-body" -> data.put("body", IDENT);
            case "business-error" -> {
                data.put("code", 500);
                data.put("message", "secret failure");
            }
            case "other-not-found" -> {
                data.put("code", 400);
                data.put("message", "Fab [OTHER] does not exist");
            }
            case "wrong-type-not-found" -> {
                data.put("code", 400);
                data.put("message", "Equipment [" + IDENT + "] does not exist");
            }
            default -> {
                data.remove("code");
                data.put("body", master());
            }
        }
        expect(IDENT, response(data));
        assertThatThrownBy(() -> execute(Map.of("ident", IDENT))).isInstanceOf(IllegalStateException.class);
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(ints = { 401, 403 })
    void deniedEnvelopeDoesNotBecomeAnEmptyFab(int code) {
        expect(IDENT, response(Map.of("code", code, "message", "denied")));
        assertThatThrownBy(() -> execute(Map.of("ident", IDENT))).isInstanceOf(MdsQueries.QueryDenied.class);
        server.verify();
    }

    @Test
    void httpPermissionDenialUsesTheBusinessPermissionResult() {
        expect(IDENT, withStatus(HttpStatus.FORBIDDEN));
        assertThatThrownBy(() -> business().run("input", this::credential, List.of(), null, id -> {
        })).isInstanceOf(MdsBusinessQuery.PermissionDenied.class);
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = { "missing", "blank", "versioned", "path", "space", "too-long", "extra" })
    void invalidTargetParametersRejectBeforeCredentials(String kind) {
        Map<String, String> args = switch (kind) {
            case "missing" -> Map.of();
            case "blank" -> Map.of("ident", " ");
            case "versioned" -> Map.of("ident", "FAB.1");
            case "path" -> Map.of("ident", "../FAB");
            case "space" -> Map.of("ident", "FAB A");
            case "too-long" -> Map.of("ident", "F".repeat(129));
            default -> Map.of("ident", IDENT, "productionDataFlag", "true");
        };
        assertThatThrownBy(() -> execute(args)).isInstanceOfAny(BusinessQueryCatalog.InvalidPlan.class,
                MdsObjectType.InvalidIdentException.class);
        assertThat(issued).hasValue(0);
        server.verify();
    }

    @Test
    void plannerExecutesTheRegisteredCapabilityOnlyAfterAccountAuthorization() {
        expect(IDENT, envelope(master()));
        var authorized = new AtomicInteger();
        var reply = business().run("input", this::credential, List.of(), null, id -> {
            assertThat(id).isEqualTo(CAPABILITY);
            assertThat(issued).hasValue(0);
            authorized.incrementAndGet();
        });
        assertThat(reply.data().capability()).isEqualTo(CAPABILITY);
        assertThat(reply.answer()).contains(IDENT);
        assertThat(authorized).hasValue(1);
        assertThat(issued).hasValue(1);
        server.verify();
    }

    @Test
    void deniedAccountGlobalScopeAndStageZeroMcpRejectBeforeCredentials() {
        assertThatThrownBy(() -> business().run("input", this::credential, List.of(), null, id -> {
            throw new MdsQueries.QueryDenied();
        })).isInstanceOf(MdsBusinessQuery.PermissionDenied.class);
        var global = new MdsBusinessQuery(new MdsQueries(http.build()),
                (catalog, message, history) -> ProposalFixtures.global(CAPABILITY, new MdsBusinessQuery.Page(0, 20)));
        assertThatThrownBy(() -> global.run("input", this::credential, List.of(), null,
                id -> fail("must reject before authorization")))
            .isInstanceOf(MdsBusinessQuery.Notice.class)
            .satisfies(e -> assertThat(((MdsBusinessQuery.Notice) e).code()).isEqualTo("QUERY_SCOPE_DENIED"));
        assertThatThrownBy(() -> MdsCapabilityCatalog.assemble(new MdsQueries(http.build()))
            .exposedExecutor(MdsCapabilityCatalog.STAGE_0_MCP_CAPABILITY_IDS)
            .execute(new BusinessQueryCatalog.Plan(CAPABILITY, Map.of("ident", IDENT)), this::credential))
            .isInstanceOf(BusinessQueryCatalog.InvalidPlan.class);
        assertThat(MdsCapabilityCatalog.STAGE_0_MCP_CAPABILITY_IDS).containsExactlyInAnyOrder("equipment.master",
                "flow.step.overview");
        assertThat(MdsObjectType.RELATED_OBJECT_TYPES).hasSize(10).doesNotContain("fab");
        assertThat(issued).hasValue(0);
        server.verify();
    }

    private static LinkedHashMap<String, Object> master() {
        return new LinkedHashMap<>(Map.of("ident", IDENT, "fabId", IDENT));
    }

    private static void set(Map<String, Object> body, String field, String kind) {
        switch (kind) {
            case "missing" -> body.remove(field);
            case "null" -> body.put(field, null);
            case "empty" -> body.put(field, "");
            case "different" -> body.put(field, "OTHER");
            case "number" -> body.put(field, 42);
            case "boolean" -> body.put(field, true);
            case "array" -> body.put(field, List.of());
            case "object" -> body.put(field, Map.of());
            default -> throw new IllegalArgumentException(kind);
        }
    }

    private MdsBusinessQuery business() {
        return new MdsBusinessQuery(new MdsQueries(http.build()),
                (catalog, message, history) -> ProposalFixtures.targeted(CAPABILITY, Map.of("ident", IDENT)));
    }

    private AgentQueryResult<?> execute(Map<String, String> args) {
        return MdsCapabilityCatalog.assemble(new MdsQueries(http.build()))
            .exposedExecutor(Set.of(CAPABILITY))
            .execute(new BusinessQueryCatalog.Plan(CAPABILITY, args), this::credential);
    }

    private static MdsDetailProjections.DetailOverview detail(AgentQueryResult<?> data) {
        return (MdsDetailProjections.DetailOverview) data.rows().getFirst();
    }

    private String credential() {
        issued.incrementAndGet();
        return "fab-user-token";
    }

    private ResponseCreator envelope(Object body) {
        return response(Map.of("code", 0, "body", body));
    }

    private ResponseCreator response(Map<String, ?> data) {
        return withSuccess(json.writeValueAsString(data), MediaType.APPLICATION_JSON);
    }

    private void expect(String ident, ResponseCreator response) {
        server.expect(requestTo("http://mds.test/api/FA01/SvcGetObjectInfo"))
            .andExpect(header("Authorization", "Bearer fab-user-token"))
            .andExpect(header("MPERM_OP_ID", "Fab_Search"))
            .andExpect(content().json(json.writeValueAsString(Map.of("ident", ident, "productionDataFlag", false))))
            .andRespond(response);
    }

}
