package quick.start.boot.mdsassistant;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatusCode;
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

class MdsRouteHistoryTest {

    private static final String CAPABILITY = "route.history";

    private static final String SOURCE = "/api/PC02/SvcGetObjectHistory";

    private final RestClient.Builder http = RestClient.builder().baseUrl("http://mds.test");

    private final MockRestServiceServer server = MockRestServiceServer.bindTo(http).build();

    private final ObjectMapper json = new ObjectMapper();

    private final AtomicInteger issued = new AtomicInteger();

    @Test
    void readsOnlyTheFirstServerPageWithHistoryPermissionAndProjectsPublicFields() {
        var entries = IntStream.range(0, 20).mapToObj(i -> entry(20 - i)).toList();
        expect(response(page(45, entries)));
        var result = execute();
        assertThat(result.capability()).isEqualTo(CAPABILITY);
        assertThat(result.source()).isEqualTo(SOURCE);
        assertThat(result.total()).isEqualTo(1);
        var report = detail(result);
        assertThat(report.ident()).isEqualTo("ROUTE.2");
        assertThat(report.statusLabel()).isEqualTo("报告已返回");
        assertThat(report.fields()).contains(new MdsDetailProjections.Field("历史记录总数", "45"),
                new MdsDetailProjections.Field("本次返回数", "20"));
        var section = report.sections().getFirst();
        assertThat(section.totalCount()).isEqualTo(45);
        assertThat(section.rows()).hasSize(20);
        assertThat(section.rows().getFirst()).containsEntry("operateTime", "2026-12-06T12:00:20")
            .containsEntry("transaction", "Modify")
            .containsEntry("hasDiff", "是");
        assertThat(section.rows().getLast()).containsEntry("operateTime", "2026-12-06T12:00:01");
        assertThat(section.truncationNote()).contains("45", "20", "未自动翻页");
        assertThat(json.writeValueAsString(report)).doesNotContain("private-file", "private-user", "raw-snapshot",
                "historyId", "preRefIdent");
        assertThat(issued).hasValue(1);
        server.verify();
    }

    @Test
    void plannerUsesTheRegisteredBoundedHistoryAfterAuthorization() {
        expect(response(page(1, List.of(entry(1)))));
        var authorized = new ArrayList<String>();
        var reply = business(ProposalFixtures.targeted(CAPABILITY, Map.of("ident", "ROUTE.2"))).run("input",
                this::credential, List.of(), null, authorized::add);
        assertThat(authorized).containsExactly(CAPABILITY);
        assertThat(reply.answer()).contains("ROUTE.2", "1", "历史");
        assertThat(reply.data().capability()).isEqualTo(CAPABILITY);
        assertThat(issued).hasValue(1);
        server.verify();
    }

    @Test
    void zeroHistoryDoesNotClaimObjectExistenceOrFetchCurrentDetails() {
        expect(response(page(0, List.of())));
        var report = detail(execute());
        assertThat(report.statusLabel()).isEqualTo("报告已返回");
        assertThat(report.sections().getFirst().totalCount()).isZero();
        assertThat(report.sections().getFirst().rows()).isEmpty();
        assertThat(report.sections().getFirst().truncationNote()).isEmpty();
        assertThat(report.notices()).anySatisfy(text -> assertThat(text).contains("不证明", "存在"));
        server.verify();
    }

    @ParameterizedTest
    @CsvSource({ "true,是", "false,否", "null,未返回", "missing,未返回" })
    void booleanChangeFlagHasExplicitUnknownSemantics(String flag, String label) {
        var row = entry(1);
        if (flag.equals("missing"))
            row.remove("hasDiff");
        else
            row.put("hasDiff", flag.equals("null") ? null : Boolean.valueOf(flag));
        expect(response(page(1, List.of(row))));
        assertThat(detail(execute()).sections().getFirst().rows().getFirst()).containsEntry("hasDiff", label);
        server.verify();
    }

    @Test
    void equalTimestampsKeepServerOrderAndSpaceSeparatedMdsTimeIsAccepted() {
        var first = entry(1);
        first.put("operateTime", "2026-12-06 12:00:01");
        first.put("transactionId", "First");
        var second = entry(1);
        second.put("transactionId", "Second");
        expect(response(page(2, List.of(first, second))));
        assertThat(detail(execute()).sections().getFirst().rows()).extracting(row -> row.get("transaction"))
            .containsExactly("First", "Second");
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = { "missing", "null" })
    void optionalTextFieldsCanBeAbsentWithoutInventingValues(String shape) {
        var row = entry(1);
        for (var key : List.of("transactionId", "preStatus", "currentStatus")) {
            if (shape.equals("missing"))
                row.remove(key);
            else
                row.put(key, null);
        }
        expect(response(page(1, List.of(row))));
        assertThat(detail(execute()).sections().getFirst().rows().getFirst()).containsEntry("transaction", "")
            .containsEntry("preStatus", "")
            .containsEntry("currentStatus", "");
        server.verify();
    }

    @ParameterizedTest
    @MethodSource("invalidPages")
    void malformedOrUnscopedHistoryFailsAsAWhole(Object body) {
        expect(response(body));
        assertThatThrownBy(this::execute).isInstanceOf(IllegalStateException.class);
        assertThat(issued).hasValue(1);
        server.verify();
    }

    private static Stream<Arguments> invalidPages() {
        var cases = new ArrayList<Object>();
        cases.add(List.of());
        cases.add("scalar");
        for (var key : List.of("pageNumber", "pageSize", "totalElements", "totalPages")) {
            for (var invalid : List.of("missing", "string", "negative", "decimal", "overflow", "null")) {
                var body = page(0, List.of());
                switch (invalid) {
                    case "missing" -> body.remove(key);
                    case "string" -> body.put(key, "1");
                    case "negative" -> body.put(key, -1);
                    case "decimal" -> body.put(key, 1.5);
                    case "overflow" -> body.put(key, 2147483648L);
                    default -> body.put(key, null);
                }
                cases.add(body);
            }
        }
        var zeroPageSize = page(0, List.of());
        zeroPageSize.put("pageSize", 0);
        cases.add(zeroPageSize);
        for (var override : List.of(Map.of("pageNumber", 2), Map.of("pageSize", 21), Map.of("totalPages", 4),
                Map.of("content", "bad"), Map.of("content", Map.of()))) {
            var body = page(0, List.of());
            body.putAll(override);
            cases.add(body);
        }
        var missingContent = page(0, List.of());
        missingContent.remove("content");
        cases.add(missingContent);
        var nullContent = page(0, List.of());
        nullContent.put("content", null);
        cases.add(nullContent);
        cases.add(page(0, List.of(entry(1))));
        cases.add(page(21, IntStream.range(0, 21).mapToObj(i -> entry(30 - i)).toList()));
        cases.add(page(1, List.of("not-an-object")));
        var nullRow = new ArrayList<Object>();
        nullRow.add(null);
        cases.add(page(1, nullRow));
        for (var key : List.of("classId", "refIdent", "operateTime")) {
            for (var invalid : List.of("missing", "null", "object", "wrong")) {
                var row = entry(1);
                switch (invalid) {
                    case "missing" -> row.remove(key);
                    case "null" -> row.put(key, null);
                    case "object" -> row.put(key, Map.of("private", "data"));
                    default -> row.put(key, "different");
                }
                cases.add(page(1, List.of(row)));
            }
        }
        for (var key : List.of("transactionId", "preStatus", "currentStatus", "hasDiff")) {
            var row = entry(1);
            row.put(key, Map.of("private", "data"));
            cases.add(page(1, List.of(row)));
        }
        var stringFlag = entry(1);
        stringFlag.put("hasDiff", "true");
        cases.add(page(1, List.of(stringFlag)));
        var blankTime = entry(1);
        blankTime.put("operateTime", "");
        cases.add(page(1, List.of(blankTime)));
        return cases.stream().map(Arguments::of);
    }

    @ParameterizedTest
    @ValueSource(ints = { 401, 403 })
    void mdsBodyDenialIsNotAnEmptyHistory(int code) {
        expect(withSuccess(json.writeValueAsString(Map.of("code", code, "message", "private-error")),
                MediaType.APPLICATION_JSON));
        assertThatThrownBy(this::execute).isInstanceOf(MdsQueries.QueryDenied.class);
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(ints = { 401, 403, 500 })
    void httpFailuresAreNotAnEmptyHistory(int status) {
        expect(withStatus(HttpStatusCode.valueOf(status)));
        assertThatThrownBy(this::execute).isInstanceOf(RuntimeException.class);
        server.verify();
    }

    @Test
    void otherMdsErrorsFailAndDoNotRetry() {
        expect(withSuccess(json.writeValueAsString(Map.of("code", 400, "message", "does not exist")),
                MediaType.APPLICATION_JSON));
        assertThatThrownBy(this::execute).isInstanceOf(IllegalStateException.class);
        server.verify();
    }

    @Test
    void nullHistoryBodyFails() {
        var envelope = new HashMap<String, Object>();
        envelope.put("code", 0);
        envelope.put("body", null);
        expect(withSuccess(json.writeValueAsString(envelope), MediaType.APPLICATION_JSON));
        assertThatThrownBy(this::execute).isInstanceOf(IllegalStateException.class);
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = { "missing", "unknown", "noVersion", "badVersion", "blank" })
    void invalidParametersRejectBeforeCredentialAcquisition(String shape) {
        Map<String, String> arguments = switch (shape) {
            case "missing" -> Map.of();
            case "unknown" -> Map.of("ident", "ROUTE.2", "pageNumber", "2");
            case "noVersion" -> Map.of("ident", "ROUTE");
            case "badVersion" -> Map.of("ident", "ROUTE.x");
            default -> Map.of("ident", " ");
        };
        assertThatThrownBy(() -> MdsCapabilityCatalog.assemble(new MdsQueries(http.build()))
            .exposedExecutor(Set.of(CAPABILITY))
            .execute(new BusinessQueryCatalog.Plan(CAPABILITY, arguments), this::credential))
            .isInstanceOfAny(BusinessQueryCatalog.InvalidPlan.class, MdsObjectType.InvalidIdentException.class);
        assertThat(issued).hasValue(0);
        server.verify();
    }

    @Test
    void scopeAuthorizationAndMcpExposureRemainBoundedBeforeCredentials() {
        var proposal = ProposalFixtures.targeted(CAPABILITY, Map.of("ident", "ROUTE.2"));
        assertThatThrownBy(() -> business(proposal).run("input", this::credential, List.of(), null, id -> {
            throw new MdsQueries.QueryDenied();
        })).isInstanceOf(MdsBusinessQuery.PermissionDenied.class);
        var global = ProposalFixtures.global(CAPABILITY, new MdsBusinessQuery.Page(0, 20));
        assertThatThrownBy(() -> business(global).run("input", this::credential, List.of(), null,
                id -> fail("must not authorize")))
            .isInstanceOf(MdsBusinessQuery.Notice.class);
        assertThatThrownBy(() -> MdsCapabilityCatalog.assemble(new MdsQueries(http.build()))
            .exposedExecutor(Set.of("route.detail"))
            .execute(new BusinessQueryCatalog.Plan(CAPABILITY, Map.of("ident", "ROUTE.2")), this::credential))
            .isInstanceOf(BusinessQueryCatalog.InvalidPlan.class);
        assertThat(MdsCapabilityCatalog.STAGE_0_MCP_CAPABILITY_IDS).containsExactlyInAnyOrder("equipment.master",
                "flow.step.overview");
        assertThat(issued).hasValue(0);
        server.verify();
    }

    private MdsBusinessQuery business(MdsBusinessQuery.Proposal proposal) {
        return new MdsBusinessQuery(new MdsQueries(http.build()), (catalog, message, turns) -> proposal);
    }

    private AgentQueryResult<?> execute() {
        return execute(new MdsQueries(http.build()));
    }

    private AgentQueryResult<?> execute(MdsQueries queries) {
        return MdsCapabilityCatalog.assemble(queries)
            .exposedExecutor(Set.of(CAPABILITY))
            .execute(new BusinessQueryCatalog.Plan(CAPABILITY, Map.of("ident", "ROUTE.2")), this::credential);
    }

    private String credential() {
        issued.incrementAndGet();
        return "history-user-token";
    }

    private static MdsDetailProjections.DetailOverview detail(AgentQueryResult<?> result) {
        return (MdsDetailProjections.DetailOverview) result.rows().getFirst();
    }

    private void expect(ResponseCreator response) {
        server.expect(requestTo("http://mds.test" + SOURCE))
            .andExpect(header("Authorization", "Bearer history-user-token"))
            .andExpect(header("MPERM_OP_ID", "Route_History"))
            .andExpect(content()
                .json(json.writeValueAsString(Map.of("queryIdent", "ROUTE.2", "pageNumber", 1, "pageSize", 20))))
            .andRespond(response);
    }

    private ResponseCreator response(Object body) {
        return withSuccess(json.writeValueAsString(Map.of("code", 0, "body", body)), MediaType.APPLICATION_JSON);
    }

    private static Map<String, Object> page(int total, List<?> rows) {
        var body = new HashMap<String, Object>();
        body.put("pageSize", 20);
        body.put("pageNumber", 1);
        body.put("totalElements", total);
        body.put("totalPages", (int) ((total + 19L) / 20));
        body.put("content", rows);
        return body;
    }

    private static Map<String, Object> entry(int second) {
        var row = new HashMap<String, Object>();
        row.put("classId", "PC02");
        row.put("refIdent", "ROUTE.2");
        row.put("operateTime", String.format("2026-12-06T12:00:%02d", second));
        row.put("transactionId", "Modify");
        row.put("preStatus", "Draft");
        row.put("currentStatus", "Released");
        row.put("hasDiff", true);
        row.put("id", 123);
        row.put("historyId", 456);
        row.put("preRefIdent", "OLD.1");
        row.put("operateUserIdent", "private-user");
        row.put("filePath", "private-file");
        row.put("snapshot", "raw-snapshot");
        return row;
    }

}
