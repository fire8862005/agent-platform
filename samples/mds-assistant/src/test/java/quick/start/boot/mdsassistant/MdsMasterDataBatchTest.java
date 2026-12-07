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
class MdsMasterDataBatchTest {

    private static final String IDENT = "MASTER_A";

    private static final List<Contract> CONTRACTS = List.of(
            new Contract("area.detail", "FA02", "Area", "Area_Search", "areaId", "区域 ID",
                    List.of(new PublicField("fabIdent", "所属工厂"), new PublicField("areaKindIdent", "区域类别"),
                            new PublicField("departmentIdent", "所属部门"), new PublicField("sectionIdent", "所属科室"),
                            new PublicField("description", "描述"), new PublicField("curSetupState", "主数据部署状态"))),
            new Contract("department.detail", "FA03", "Department", "Department_Search", "departmentId", "部门 ID",
                    List.of(new PublicField("description", "描述"), new PublicField("curSetupState", "主数据部署状态"))),
            new Contract("bom.detail", "PR13", "Bill Of Material", "Bill_of_Material_Search", "bomId", "BOM ID",
                    List.of(new PublicField("description", "描述"), new PublicField("curSetupState", "主数据部署状态"))),
            new Contract("carrier.detail", "DR06", "Carrier", "Carrier_Search", "carrierId", "载具 ID",
                    List.of(new PublicField("carrierCategoryIdent", "载具类别"), new PublicField("fabId", "所属工厂"),
                            new PublicField("contents", "容纳内容"), new PublicField("usageTypeIdent", "用途类型"),
                            new PublicField("description", "描述"), new PublicField("curSetupState", "主数据部署状态"))),
            new Contract("carrier_category.detail", "DR07", "Carrier Category", "Carrier_Category_Search",
                    "carrierCategoryId", "载具类别 ID",
                    List.of(new PublicField("description", "描述"), new PublicField("curSetupState", "主数据部署状态"))),
            new Contract("carrier_usage_type.detail", "DR11", "Carrier Usage Type", "Carrier_Usage_Type_Search",
                    "carrierUsageTypeId", "载具用途类型 ID",
                    List.of(new PublicField("description", "描述"), new PublicField("curSetupState", "主数据部署状态"))),
            new Contract("reticle.detail", "DR04", "Reticle", "Reticle_Search", "reticleId", "光罩 ID",
                    List.of(new PublicField("fabId", "所属工厂"), new PublicField("reticleGroupIdent", "光罩组"),
                            new PublicField("partNumber", "部件编号"), new PublicField("serialNumber", "序列号"),
                            new PublicField("status", "光罩状态"), new PublicField("description", "描述"),
                            new PublicField("curSetupState", "主数据部署状态"))),
            new Contract("reticle_group.detail", "DR05", "Reticle Group", "Reticle_Group_Search", "reticleGroupId",
                    "光罩组 ID",
                    List.of(new PublicField("description", "描述"), new PublicField("curSetupState", "主数据部署状态"))),
            new Contract("reticle_pod.detail", "DR08", "Reticle Pod", "Reticle_Pod_Search", "reticlePodId", "光罩盒 ID",
                    List.of(new PublicField("reticlePodTypeIdent", "光罩盒类型"), new PublicField("fabId", "所属工厂"),
                            new PublicField("description", "描述"), new PublicField("curSetupState", "主数据部署状态"))),
            new Contract("reticle_pod_type.detail", "DR09", "Reticle Pod Type", "Reticle_Pod_Type_Search",
                    "reticlePodTypeId", "光罩盒类型 ID",
                    List.of(new PublicField("description", "描述"), new PublicField("curSetupState", "主数据部署状态"))));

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
            body.put(field.key(), "value-" + field.key());
            expected.add(new MdsDetailProjections.Field(field.label(), "value-" + field.key()));
        }
        body.putAll(Map.of("ownerIdent", "secret-owner", "permission", Map.of("read", "secret-role"), "classLog",
                Map.of("user", "secret-user"), "cdaList", List.of("secret-cda"), "sectionList",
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
        return contracts().flatMap(c -> Stream.of("ident", c.idKey())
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
                    .of(Map.<String, String>of(), Map.of("ident", " "), Map.of("ident", "A.1"), Map.of("ident", "../A"),
                            Map.of("ident", "A B"), Map.of("ident", "A".repeat(129)),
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

    private static Map<String, Object> master(Contract c) {
        return new LinkedHashMap<>(Map.of("ident", IDENT, c.idKey(), IDENT));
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

    private record Contract(String id, String classId, String className, String permission, String idKey,
            String idLabel, List<PublicField> fields) {
    }

    private record PublicField(String key, String label) {
    }

}
