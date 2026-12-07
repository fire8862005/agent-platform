package quick.start.boot.mdsassistant;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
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

/** 独立于生产目录的源码契约夹具，经完整目录与 HTTP 边界验证整批主数据。 */
class MdsCodeDetailsBatchTest {

    private static final String IDENT = "GROUP_A.CODE_B";

    private static final List<Contract> CONTRACTS = List.of(
            new Contract("reason_code.detail", "CS02", "Reason Code", "Reason_Code_Search", "reasonCategoryId",
                    "reasonCodeId", "原因代码 ID",
                    List.of(new PublicField("reasonCategoryId", "原因类别"), new PublicField("reasonCodeId", "原因代码"),
                            new PublicField("releaseCode", "解除代码"), new PublicField("abnormalMark", "异常标记"),
                            new PublicField("notificationIdent", "通知标识"), new PublicField("description", "描述"),
                            new PublicField("curSetupState", "主数据部署状态"))),
            new Contract("message_code.detail", "CS03", "Message Code", "Message_Code_Search", "service", "messageCode",
                    "消息代码 ID",
                    List.of(new PublicField("service", "所属服务"), new PublicField("messageCode", "消息代码"),
                            new PublicField("notificationIdent", "通知标识"), new PublicField("description", "描述"),
                            new PublicField("curSetupState", "主数据部署状态"))),
            new Contract("cda_code.detail", "CS13", "Customer Defined Attribute Code", "Customer_Defined_Code_Search",
                    "customerDefTypeIdent", "customerDefCode", "自定义属性代码 ID",
                    List.of(new PublicField("customerDefTypeIdent", "自定义属性类型"),
                            new PublicField("customerDefCode", "自定义属性代码"), new PublicField("description", "描述"),
                            new PublicField("curSetupState", "主数据部署状态"))));

    private final RestClient.Builder http = RestClient.builder().baseUrl("http://mds.test");

    private final MockRestServiceServer server = MockRestServiceServer.bindTo(http).build();

    private final AtomicInteger issued = new AtomicInteger();

    private final ObjectMapper json = new ObjectMapper();

    static Stream<Contract> contracts() {
        return CONTRACTS.stream();
    }

    @ParameterizedTest
    @MethodSource("contracts")
    void targetedReadUsesExactPermissionAndOnlyExposesDeclaredFields(Contract c) {
        var body = master(c);
        var expected = new java.util.ArrayList<MdsDetailProjections.Field>();
        expected.add(new MdsDetailProjections.Field(c.idLabel(), IDENT));
        for (var field : c.fields()) {
            if (!List.of(c.groupKey(), c.codeKey()).contains(field.key()))
                body.put(field.key(), "value-" + field.key());
            expected.add(new MdsDetailProjections.Field(field.label(), (String) body.get(field.key())));
        }
        body.putAll(Map.of("ownerIdent", "secret-owner", "permission", Map.of("read", "secret-role"), "classLog",
                Map.of("user", "secret-user"), "cdaList", List.of("secret-cda"), "departmentSectionList",
                List.of("secret-section"), "billOfMaterialPartsList", List.of("secret-part"), "areaEqpList",
                List.of("secret-eqp")));
        expect(c, envelope(body));
        var reply = business(c).run("input", this::credential, List.of(), null, id -> {
            assertThat(id).isEqualTo(c.id());
            assertThat(issued).hasValue(0);
        });
        var result = reply.data();
        assertThat(result.total()).isEqualTo(1);
        assertThat(result.source()).isEqualTo("/api/" + c.classId() + "/SvcGetObjectInfo");
        assertThat(result.capability()).isEqualTo(c.id());
        assertThat(result.displayMode()).isEqualTo("detail");
        var detail = (MdsDetailProjections.DetailOverview) result.rows().getFirst();
        assertThat(detail.ident()).isEqualTo(IDENT);
        assertThat(detail.fields()).containsExactlyElementsOf(expected);
        assertThat(detail.sections()).isEmpty();
        assertThat(detail.notices()).isEmpty();
        assertThat(reply.answer()).contains(IDENT);
        assertThat(json.writeValueAsString(result)).doesNotContain("secret-", "ownerIdent", "permission", "classLog",
                "cdaList");
        assertThat(issued).hasValue(1);
        server.verify();
    }

    @ParameterizedTest
    @MethodSource("contracts")
    void exactNotFoundIsEmptyAndNeverClaimsSuccess(Contract c) {
        expect(c, response(Map.of("code", 400, "message", c.className() + " [" + IDENT + "] does not exist")));
        var reply = business(c).run("input", this::credential, List.of(), null, id -> {
        });
        assertThat(reply.data().rows()).isEmpty();
        assertThat(reply.data().total()).isZero();
        assertThat(reply.answer()).contains("未返回匹配记录");
        server.verify();
    }

    static Stream<Arguments> identityCases() {
        return contracts().flatMap(c -> Stream.of("ident", c.groupKey(), c.codeKey())
            .flatMap(field -> Stream.of("missing", "null", "foreign", "number", "boolean", "array", "object")
                .map(kind -> Arguments.of(c, field, kind))));
    }

    @ParameterizedTest
    @MethodSource("identityCases")
    void malformedOrForeignIdentityFailsClosed(Contract c, String field, String kind) {
        var body = master(c);
        corrupt(body, field, kind);
        expect(c, envelope(body));
        assertThatThrownBy(() -> execute(c, Map.of("ident", IDENT))).isInstanceOf(IllegalStateException.class);
        server.verify();
    }

    static Stream<Arguments> optionalCases() {
        return contracts().flatMap(c -> c.fields()
            .stream()
            .filter(field -> !List.of(c.groupKey(), c.codeKey()).contains(field.key()))
            .flatMap(field -> Stream.of("missing", "null", "number", "boolean", "array", "object")
                .map(kind -> Arguments.of(c, field, kind))));
    }

    @ParameterizedTest
    @MethodSource("optionalCases")
    void optionalFieldsAcceptAbsenceButRejectCoercion(Contract c, PublicField field, String kind) {
        var body = master(c);
        corrupt(body, field.key(), kind);
        expect(c, envelope(body));
        if (List.of("missing", "null").contains(kind)) {
            var result = execute(c, Map.of("ident", IDENT));
            var detail = (MdsDetailProjections.DetailOverview) result.rows().getFirst();
            assertThat(detail.fields()).filteredOn(f -> f.label().equals(field.label()))
                .containsExactly(new MdsDetailProjections.Field(field.label(), ""));
        }
        else {
            assertThatThrownBy(() -> execute(c, Map.of("ident", IDENT))).isInstanceOf(IllegalStateException.class);
        }
        server.verify();
    }

    static Stream<Arguments> invalidInputs() {
        return contracts().flatMap(
                c -> Stream
                    .of(Map.<String, String>of(), Map.of("ident", " "), Map.of("ident", "A"), Map.of("ident", "A.B.C"),
                            Map.of("ident", "../A"), Map.of("ident", "A B.C"), Map.of("ident", "A".repeat(129) + ".B"),
                            Map.of("ident", "A." + "B".repeat(129)), Map.of("ident", ".B"), Map.of("ident", "A."),
                            Map.of("ident", IDENT, "productionDataFlag", "true"))
                    .map(args -> Arguments.of(c, args)));
    }

    @ParameterizedTest
    @MethodSource("invalidInputs")
    void invalidInputNeverRequestsCredentials(Contract c, Map<String, String> args) {
        assertThatThrownBy(() -> execute(c, args)).isInstanceOfAny(BusinessQueryCatalog.InvalidPlan.class,
                MdsObjectType.InvalidIdentException.class);
        assertThat(issued).hasValue(0);
        server.verify();
    }

    static Stream<Arguments> failures() {
        return contracts().flatMap(
                c -> Stream.of("401", "403", "http403", "foreign-missing", "wrong-class", "business-error", "bad-body")
                    .map(kind -> Arguments.of(c, kind)));
    }

    @ParameterizedTest
    @MethodSource("failures")
    void downstreamDenialAndMalformedResultsNeverBecomeSuccess(Contract c, String kind) {
        ResponseCreator response = switch (kind) {
            case "401", "403" -> response(Map.of("code", Integer.parseInt(kind)));
            case "http403" -> withStatus(HttpStatus.FORBIDDEN);
            case "foreign-missing" ->
                response(Map.of("code", 400, "message", c.className() + " [OTHER] does not exist"));
            case "wrong-class" -> response(Map.of("code", 400, "message", "Other [" + IDENT + "] does not exist"));
            case "bad-body" -> envelope(List.of());
            default -> response(Map.of("code", 500));
        };
        expect(c, response);
        if (List.of("401", "403", "http403").contains(kind)) {
            assertThatThrownBy(() -> business(c).run("input", this::credential, List.of(), null, id -> {
            })).isInstanceOf(MdsBusinessQuery.PermissionDenied.class);
        }
        else {
            assertThatThrownBy(() -> execute(c, Map.of("ident", IDENT))).isInstanceOf(IllegalStateException.class);
        }
        server.verify();
    }

    @ParameterizedTest
    @MethodSource("contracts")
    void accountDenialGlobalScopeAndMcpStayClosedBeforeCredentials(Contract c) {
        assertThatThrownBy(() -> business(c).run("input", this::credential, List.of(), null, id -> {
            throw new MdsQueries.QueryDenied();
        })).isInstanceOf(MdsBusinessQuery.PermissionDenied.class);
        var global = new MdsBusinessQuery(new MdsQueries(http.build()),
                (catalog, message, history) -> ProposalFixtures.global(c.id(), new MdsBusinessQuery.Page(0, 20)));
        assertThatThrownBy(() -> global.run("input", this::credential, List.of(), null,
                id -> fail("global scope must be rejected")))
            .isInstanceOf(MdsBusinessQuery.Notice.class)
            .satisfies(e -> assertThat(((MdsBusinessQuery.Notice) e).code()).isEqualTo("QUERY_SCOPE_DENIED"));
        assertThatThrownBy(() -> MdsCapabilityCatalog.assemble(new MdsQueries(http.build()))
            .exposedExecutor(MdsCapabilityCatalog.STAGE_0_MCP_CAPABILITY_IDS)
            .execute(new BusinessQueryCatalog.Plan(c.id(), Map.of("ident", IDENT)), this::credential))
            .isInstanceOf(BusinessQueryCatalog.InvalidPlan.class);
        assertThat(MdsObjectType.RELATED_OBJECT_TYPES).hasSize(10).doesNotContain(c.id().replace(".detail", ""));
        assertThat(issued).hasValue(0);
        server.verify();
    }

    static Stream<Arguments> validIdentifiers() {
        return contracts().flatMap(c -> Stream.of(false, true)
            .flatMap(versioned -> Stream
                .of("A.B", "A.0", "A.1234567890123", "A_B.C-D", "A".repeat(128) + "." + "B".repeat(128))
                .map(ident -> Arguments.of(c, versioned, ident))));
    }

    @ParameterizedTest
    @MethodSource("validIdentifiers")
    void compositeIdentityDoesNotBorrowRecipeVersionRules(Contract c, boolean recipeVersions, String ident) {
        var queries = org.mockito.Mockito.mock(MdsQueries.class);
        org.mockito.Mockito.when(queries.recipeVersionControl()).thenReturn(recipeVersions);
        var metadata = MdsCapabilityCatalog.assemble(queries).metadata();
        var result = MdsCapabilityCatalog.assemble(queries)
            .exposedExecutor(Set.of(c.id()))
            .execute(new BusinessQueryCatalog.Plan(c.id(), Map.of("ident", ident)), () -> "token");
        assertThat(result.total()).isZero();
        org.mockito.Mockito.verify(queries)
            .getObjectInfo(
                    org.mockito.ArgumentMatchers.argThat(ref -> ref.queryIdent().equals(ident)
                            && ref.objectInfoResponseIdent().equals(ident) && ref.type().classId().equals(c.classId())),
                    org.mockito.ArgumentMatchers.eq("token"));
        var description = metadata.descriptions().stream().filter(d -> d.id().equals(c.id())).findFirst().orElseThrow();
        var parameter = description.parameters().getFirst();
        assertThat(parameter.schema().maxLength()).isEqualTo(257);
        assertThat(java.util.regex.Pattern.matches(parameter.schema().pattern(), ident)).isTrue();
        assertThat(metadata.meta(c.id()).shape()).isEqualTo(MdsQueryContract.Shape.OBJECT_DETAIL);
    }

    @ParameterizedTest
    @MethodSource("contracts")
    void bothComponentsAreRequiredAndTheWholeIdentifierCannotAliasOneComponent(Contract c) {
        var body = master(c);
        body.put(c.codeKey(), IDENT);
        expect(c, envelope(body));
        assertThatThrownBy(() -> execute(c, Map.of("ident", IDENT))).isInstanceOf(IllegalStateException.class);
        server.verify();
    }

    @org.junit.jupiter.api.Test
    void batchAddsExactlyThreeCapabilitiesAndPreservesMcpExposure() {
        var metadata = MdsCapabilityCatalog.assemble(org.mockito.Mockito.mock(MdsQueries.class)).metadata();
        assertThat(metadata.descriptions()).hasSize(41);
        assertThat(metadata.capabilityIds()).contains("reason_code.detail", "message_code.detail", "cda_code.detail");
        assertThat(MdsCapabilityCatalog.STAGE_0_MCP_CAPABILITY_IDS).containsExactlyInAnyOrder("equipment.master",
                "flow.step.overview");
    }

    static Stream<Arguments> malformedIdentifiers() {
        return contracts().flatMap(c -> Stream.of(false, true)
            .flatMap(versioned -> Stream
                .<String>of(null, "", " ", "A", ".B", "A.", "A.B.C", "A/B.C", "A B.C", "中文.CODE",
                        "A".repeat(129) + ".B", "A." + "B".repeat(129))
                .map(ident -> Arguments.of(c, versioned, ident))));
    }

    @ParameterizedTest
    @MethodSource("malformedIdentifiers")
    void directTypeBoundaryRejectsMalformedCompoundIdentity(Contract c, boolean versioned, String ident) {
        var type = java.util.Arrays.stream(MdsObjectType.values())
            .filter(t -> t.classId().equals(c.classId()))
            .findFirst()
            .orElseThrow();
        assertThatThrownBy(() -> type.resolve(ident, versioned))
            .isInstanceOf(MdsObjectType.InvalidIdentException.class);
    }

    private static Map<String, Object> master(Contract c) {
        return new LinkedHashMap<>(Map.of("ident", IDENT, c.groupKey(), "GROUP_A", c.codeKey(), "CODE_B"));
    }

    private static void corrupt(Map<String, Object> body, String key, String kind) {
        switch (kind) {
            case "missing" -> body.remove(key);
            case "null" -> body.put(key, null);
            case "foreign" -> body.put(key, "OTHER");
            case "number" -> body.put(key, 42);
            case "boolean" -> body.put(key, true);
            case "array" -> body.put(key, List.of());
            case "object" -> body.put(key, Map.of());
            default -> throw new IllegalArgumentException(kind);
        }
    }

    private AgentQueryResult<?> execute(Contract c, Map<String, String> args) {
        return MdsCapabilityCatalog.assemble(new MdsQueries(http.build()))
            .exposedExecutor(Set.of(c.id()))
            .execute(new BusinessQueryCatalog.Plan(c.id(), args), this::credential);
    }

    private MdsBusinessQuery business(Contract c) {
        return new MdsBusinessQuery(new MdsQueries(http.build()),
                (catalog, message, history) -> ProposalFixtures.targeted(c.id(), Map.of("ident", "  " + IDENT + "  ")));
    }

    private String credential() {
        issued.incrementAndGet();
        return "batch-user-token";
    }

    private ResponseCreator envelope(Object body) {
        return response(Map.of("code", 0, "body", body));
    }

    private ResponseCreator response(Map<String, ?> body) {
        return withSuccess(json.writeValueAsString(body), MediaType.APPLICATION_JSON);
    }

    private void expect(Contract c, ResponseCreator response) {
        server.expect(requestTo("http://mds.test/api/" + c.classId() + "/SvcGetObjectInfo"))
            .andExpect(header("Authorization", "Bearer batch-user-token"))
            .andExpect(header("MPERM_OP_ID", c.permission()))
            .andExpect(content().json(json.writeValueAsString(Map.of("ident", IDENT, "productionDataFlag", false))))
            .andRespond(response);
    }

    private record Contract(String id, String classId, String className, String permission, String groupKey,
            String codeKey, String idLabel, List<PublicField> fields) {
    }

    private record PublicField(String key, String label) {
    }

}
