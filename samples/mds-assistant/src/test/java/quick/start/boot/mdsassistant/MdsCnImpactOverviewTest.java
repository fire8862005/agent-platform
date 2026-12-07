package quick.start.boot.mdsassistant;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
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

class MdsCnImpactOverviewTest {

    private static final String CAPABILITY = "cn.impact.overview";

    private static final String CN = "CN-1";

    private final RestClient.Builder http = RestClient.builder().baseUrl("http://mds.test");

    private final MockRestServiceServer server = MockRestServiceServer.bindTo(http).build();

    private final ObjectMapper json = new ObjectMapper();

    private final AtomicInteger issued = new AtomicInteger();

    @Test
    void expandsOnlyValidatedContentsOnceAndPreservesDirectionScopeAndActualCounts() {
        parent();
        contents(List.of(binding("Step", "S.1"), binding("Logical Recipe", "L"), binding("Logical Recipe", "L.0"),
                binding("Step", " S.1 ")));
        var first = report("S.1");
        first.put("inUsedRelatedReport", tree("PC02", List.of(leaf("R.1"), leaf("R.2"))));
        first.put("usingProductionRelatedReport", tree("CN", List.of(leaf("CN-OTHER"))));
        related("PC01", "Step_Report", "S.1", first);
        related("EQ10", "Logical_Recipe_Report", "L.0", report("L.0"));
        var result = execute();
        assertThat(result.capability()).isEqualTo(CAPABILITY);
        assertThat(result.total()).isEqualTo(1);
        assertThat(result.source()).contains("SvcGetObjectInfo", "SvcGetCnContents", "SvcRelatedObject");
        var detail = detail(result);
        assertThat(detail.ident()).isEqualTo(CN);
        assertThat(detail.fields()).contains(new MdsDetailProjections.Field("绑定对象总数", "4"),
                new MdsDetailProjections.Field("已查询关联对象数", "2"), new MdsDetailProjections.Field("关联记录总数", "3"));
        var inUsed = section(detail, "被谁引用（InUsed 影响面）");
        assertThat(inUsed.totalCount()).isEqualTo(2);
        assertThat(inUsed.rows().getFirst()).containsEntry("sourceClass", "PC01")
            .containsEntry("sourceIdent", "S.1")
            .containsEntry("scope", "当前视图")
            .containsEntry("targetClass", "PC02")
            .containsEntry("targetIdent", "R.1");
        assertThat(section(detail, "依赖对象（Using 上游依赖）").rows().getFirst()).containsEntry("scope", "生产视图");
        assertThat(String.join(" ", detail.notices())).contains("不证明", "一层");
        assertThat(json.writeValueAsString(result)).doesNotContain("private-origin", "private-snapshot",
                "private-operator");
        assertThat(issued).hasValue(1);
        server.verify();
    }

    @Test
    void missingParentShortCircuitsContentsAndReports() {
        expect("/api/CN/SvcGetObjectInfo", "Change_Notice_Search", Map.of("ident", CN, "productionDataFlag", false),
                withSuccess(
                        json.writeValueAsString(Map.of("code", 400, "message", "Change Notice [CN-1] does not exist")),
                        MediaType.APPLICATION_JSON));
        assertThat(execute().total()).isZero();
        server.verify();
    }

    @Test
    void emptyContentsKeepsTheParentAndMakesNoReportCalls() {
        parent();
        contents(List.of());
        var detail = detail(execute());
        assertThat(detail.fields()).contains(new MdsDetailProjections.Field("绑定对象总数", "0"),
                new MdsDetailProjections.Field("已查询关联对象数", "0"));
        assertThat(detail.notices()).anyMatch(s -> s.contains("未绑定"));
        server.verify();
    }

    @Test
    void zeroReportsDoNotClaimThatBoundObjectsExist() {
        parent();
        contents(List.of(binding("Equipment", "EQ")));
        related("EQ01", "Equipment_Report", "EQ", report("EQ"));
        var detail = detail(execute());
        assertThat(section(detail, "被谁引用（InUsed 影响面）").totalCount()).isZero();
        assertThat(String.join(" ", detail.notices())).contains("不证明");
        server.verify();
    }

    @Test
    void normalizedIdentifierIsDeduplicatedPerTypeRatherThanAcrossTypes() {
        parent();
        contents(List.of(binding("Route", "S.1"), binding("Step", "S.1")));
        related("PC02", "Route_Report", "S.1", report("S.1"));
        related("PC01", "Step_Report", "S.1", report("S.1"));
        assertThat(detail(execute()).fields()).contains(new MdsDetailProjections.Field("已查询关联对象数", "2"));
        server.verify();
    }

    @Test
    void tenDistinctReferencesAndFiftyDuplicateContentRowsAreAccepted() {
        parent();
        contents(IntStream.range(0, 50).mapToObj(i -> binding("Equipment", "EQ" + (i % 10))).toList());
        for (int i = 0; i < 10; i++)
            related("EQ01", "Equipment_Report", "EQ" + i, report("EQ" + i));
        assertThat(detail(execute()).fields()).contains(new MdsDetailProjections.Field("绑定对象总数", "50"),
                new MdsDetailProjections.Field("已查询关联对象数", "10"));
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(ints = { 11, 51 })
    void excessiveReferenceOrContentCountRejectsBeforeAnyReportCall(int count) {
        parent();
        contents(IntStream.range(0, count).mapToObj(i -> binding("Equipment", "EQ" + (count == 51 ? 0 : i))).toList());
        assertThatThrownBy(this::execute).isInstanceOf(IllegalStateException.class);
        server.verify();
    }

    @Test
    void fullContentSetIsValidatedBeforeTheFirstReportCall() {
        parent();
        contents(List.of(binding("Equipment", "EQ"), binding("User", "admin")));
        assertThatThrownBy(this::execute).isInstanceOf(IllegalStateException.class);
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = { "RCP", "Default.RCP", "RCP.2" })
    void recipeReferenceWithoutItsCompleteServerIdentityIsRejected(String ident) {
        parent();
        contents(List.of(binding("Machine Recipe", ident)));
        assertThatThrownBy(() -> execute(new MdsQueries(http.build(), true))).isInstanceOf(IllegalStateException.class);
        server.verify();
    }

    @Test
    void recipeWithLostNamespaceIsRejectedWhenVersionControlIsOff() {
        parent();
        contents(List.of(binding("Machine Recipe", "RCP")));
        assertThatThrownBy(this::execute).isInstanceOf(IllegalStateException.class);
        server.verify();
    }

    @Test
    void explicitVersionedRecipeIdentityUsesItsActualNamespace() {
        parent();
        contents(List.of(binding("Machine Recipe", "Factory.RCP.2")));
        related("EQ11", "Machine_Recipe_Report", "Factory.RCP.2", report("Factory.RCP.2"));
        assertThat(detail(execute(new MdsQueries(http.build(), true))).fields())
            .contains(new MdsDetailProjections.Field("已查询关联对象数", "1"));
        server.verify();
    }

    @ParameterizedTest
    @MethodSource("badContents")
    void malformedOrForeignContentsRejectBeforeReports(Object body) {
        parent();
        contents(body);
        assertThatThrownBy(this::execute).isInstanceOf(IllegalStateException.class);
        server.verify();
    }

    static Stream<Object> badContents() {
        var cases = new ArrayList<Object>(List.of(Map.of(), "bad", 42, List.of("row")));
        for (String field : List.of("changeNoticeId", "className", "objIdent")) {
            var missing = new LinkedHashMap<>(binding("Step", "S.1"));
            missing.remove(field);
            cases.add(List.of(missing));
            for (Object value : List.of("", 42, Map.of("value", "S.1"))) {
                var wrong = new LinkedHashMap<>(binding("Step", "S.1"));
                wrong.put(field, value);
                cases.add(List.of(wrong));
            }
        }
        cases.add(List.of(Map.of("changeNoticeId", "CN-OTHER", "className", "Step", "objIdent", "S.1")));
        cases.add(List.of(binding("PC01", "S.1")));
        cases.add(List.of(binding("Step", "S")));
        cases.add(List.of(binding("Step", "../S.1")));
        cases.add(List.of(binding("Calculation Formula", "F")));
        var badDescription = new LinkedHashMap<>(binding("Step", "S.1"));
        badDescription.put("description", List.of("bad"));
        cases.add(List.of(badDescription));
        return Stream.concat(Stream.of((Object) null), cases.stream());
    }

    @ParameterizedTest
    @MethodSource("badReports")
    void malformedOrForeignReportFailsTheWholePlan(Object body) {
        parent();
        contents(List.of(binding("Step", "S.1")));
        related("PC01", "Step_Report", "S.1", body);
        assertThatThrownBy(this::execute).isInstanceOf(IllegalStateException.class);
        server.verify();
    }

    static Stream<Object> badReports() {
        var values = new ArrayList<Object>(List.of("bad", 42, List.of(), Map.of("ident", "OTHER")));
        for (String key : List.of("ident", "usingRelatedReport", "usingProductionRelatedReport", "inUsedRelatedReport",
                "inUsedProductionRelatedReport")) {
            var missing = report("S.1");
            missing.remove(key);
            values.add(missing);
            var malformed = report("S.1");
            malformed.put(key, 42);
            values.add(malformed);
        }
        values.add(withTree(Map.of()));
        values.add(withTree(Map.of("relatedReportChildrenList", List.of("bad"))));
        values.add(withTree(tree("USER", List.of(leaf("admin")))));
        values.add(withTree(tree("PC01", List.of("bad"))));
        for (String field : List.of("label", "curSetupState", "active", "reserve", "obsolete")) {
            var bad = new LinkedHashMap<String, Object>();
            bad.put("label", "S.2");
            bad.put(field, 42);
            values.add(withTree(tree("PC01", List.of(bad))));
        }
        values.add(withTree(tree("PC01", List.of(Map.of("label", "")))));
        values.add(withTree(tree("PC01", List.of(Map.of("label", "S.2", "classId", "PC02")))));
        values.add(withTree(
                tree("PC01", List.of(Map.of("label", "S.2", "relatedReportChildrenList", List.of(leaf("S.3")))))));
        values.add(withTree(Map.of("relatedReportChildrenList", List.of(Map.of("classId", "PC01")))));
        return Stream.concat(Stream.of((Object) null), values.stream());
    }

    @Test
    void twoHundredRecordsAreCountedButOnlyFiftyAreDisplayedPerSection() {
        parent();
        contents(List.of(binding("Step", "S.1")));
        related("PC01", "Step_Report", "S.1",
                withTree(tree("PC02", IntStream.range(0, 200).mapToObj(i -> leaf("R." + i)).toList())));
        var detail = detail(execute());
        var section = section(detail, "被谁引用（InUsed 影响面）");
        assertThat(section.totalCount()).isEqualTo(200);
        assertThat(section.rows()).hasSize(50);
        assertThat(section.truncationNote()).contains("200", "50");
        assertThat(detail.fields()).contains(new MdsDetailProjections.Field("关联记录总数", "200"));
        server.verify();
    }

    @Test
    void moreThanTwoHundredRecordsAcrossObjectsFailBeforeTheNextReport() {
        parent();
        contents(List.of(binding("Step", "S.1"), binding("Step", "S.2"), binding("Step", "S.3")));
        related("PC01", "Step_Report", "S.1",
                withTree(tree("PC02", IntStream.range(0, 200).mapToObj(i -> leaf("R." + i)).toList())));
        var second = report("S.2");
        second.put("inUsedRelatedReport", tree("PC02", List.of(leaf("R.201"))));
        related("PC01", "Step_Report", "S.2", second);
        assertThatThrownBy(this::execute).isInstanceOf(IllegalStateException.class);
        server.verify();
    }

    @Test
    void anOversizedSingleReportIsRejected() {
        parent();
        contents(List.of(binding("Step", "S.1")));
        related("PC01", "Step_Report", "S.1",
                withTree(tree("PC02", IntStream.range(0, 201).mapToObj(i -> leaf("R." + i)).toList())));
        assertThatThrownBy(this::execute).isInstanceOf(IllegalStateException.class);
        server.verify();
    }

    @Test
    void denialAtAChildReportStopsThePlanWithoutReturningPartialResults() {
        parent();
        contents(List.of(binding("Step", "S.1"), binding("Step", "S.2")));
        expect("/api/PC01/SvcRelatedObject", "Step_Report", Map.of("ident", "S.1"),
                withSuccess("{\"code\":403}", MediaType.APPLICATION_JSON));
        assertThatThrownBy(this::execute).isInstanceOf(MdsQueries.QueryDenied.class);
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = { "contents", "last-report" })
    void oneDeadlineCoversParentContentsReportsAndFinalAssembly(String stage) {
        var now = new AtomicReference<>(Instant.EPOCH);
        var clock = new Clock() {
            public ZoneOffset getZone() {
                return ZoneOffset.UTC;
            }

            public Clock withZone(java.time.ZoneId zone) {
                return this;
            }

            public Instant instant() {
                return now.get();
            }
        };
        parent();
        var contentResponse = response(List.of(binding("Step", "S.1")));
        if (stage.equals("contents")) {
            expect("/api/CN/SvcGetCnContents", "Change_Notice_Search", Map.of("ident", CN, "productionDataFlag", false),
                    request -> {
                        now.set(Instant.EPOCH.plusSeconds(21));
                        return contentResponse.createResponse(request);
                    });
        }
        else {
            contents(List.of(binding("Step", "S.1")));
            var last = response(report("S.1"));
            expect("/api/PC01/SvcRelatedObject", "Step_Report", Map.of("ident", "S.1"), request -> {
                now.set(Instant.EPOCH.plusSeconds(21));
                return last.createResponse(request);
            });
        }
        assertThatThrownBy(() -> execute(new MdsQueries(http.build(), false, Duration.ofSeconds(20), clock)))
            .isInstanceOf(BusinessQueryPlanExecutor.PlanDeadlineExceededException.class);
        server.verify();
    }

    @Test
    void plannerUsesTheRegisteredPlanAfterAccountAuthorization() {
        parent();
        contents(List.of());
        var authorized = new AtomicInteger();
        var reply = business().run("input", this::credential, List.of(), null, id -> {
            assertThat(id).isEqualTo(CAPABILITY);
            assertThat(issued).hasValue(0);
            authorized.incrementAndGet();
        });
        assertThat(reply.data().capability()).isEqualTo(CAPABILITY);
        assertThat(reply.answer()).contains(CN);
        assertThat(authorized).hasValue(1);
        assertThat(issued).hasValue(1);
        server.verify();
    }

    @Test
    void deniedAuthorizationGlobalScopeAndUnexposedCapabilityRejectBeforeCredentials() {
        assertThatThrownBy(() -> business().run("input", this::credential, List.of(), null, id -> {
            throw new MdsQueries.QueryDenied();
        })).isInstanceOf(MdsBusinessQuery.PermissionDenied.class);
        var global = new MdsBusinessQuery(new MdsQueries(http.build()),
                (catalog, message, history) -> ProposalFixtures.global(CAPABILITY, new MdsBusinessQuery.Page(0, 20)));
        assertThatThrownBy(
                () -> global.run("input", this::credential, List.of(), null, id -> fail("authorization must not run")))
            .isInstanceOf(MdsBusinessQuery.Notice.class)
            .satisfies(e -> assertThat(((MdsBusinessQuery.Notice) e).code()).isEqualTo("QUERY_SCOPE_DENIED"));
        assertThatThrownBy(() -> MdsCapabilityCatalog.assemble(new MdsQueries(http.build()))
            .exposedExecutor(Set.of("cn.overview"))
            .execute(new BusinessQueryCatalog.Plan(CAPABILITY, Map.of("ident", CN)), this::credential))
            .isInstanceOf(RuntimeException.class);
        assertThat(issued).hasValue(0);
        assertThat(MdsCapabilityCatalog.STAGE_0_MCP_CAPABILITY_IDS).containsExactlyInAnyOrder("equipment.master",
                "flow.step.overview");
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = { "missing", "extra", "versioned", "path" })
    void invalidParametersRejectBeforeCredentials(String kind) {
        Map<String, String> args = switch (kind) {
            case "missing" -> Map.of();
            case "extra" -> Map.of("ident", CN, "depth", "2");
            case "versioned" -> Map.of("ident", "CN.1");
            default -> Map.of("ident", "../CN");
        };
        assertThatThrownBy(() -> MdsCapabilityCatalog.assemble(new MdsQueries(http.build()))
            .exposedExecutor(Set.of(CAPABILITY))
            .execute(new BusinessQueryCatalog.Plan(CAPABILITY, args), this::credential))
            .isInstanceOfAny(BusinessQueryCatalog.InvalidPlan.class, MdsObjectType.InvalidIdentException.class);
        assertThat(issued).hasValue(0);
        server.verify();
    }

    @ParameterizedTest
    @MethodSource("allowedTypes")
    void eachAllowlistedTypeUsesItsOwnReportPermission(String name, String classId, String permission, String ident) {
        parent();
        contents(List.of(binding(name, ident)));
        related(classId, permission, ident, report(ident));
        assertThat(detail(execute(new MdsQueries(http.build(), true))).fields())
            .contains(new MdsDetailProjections.Field("已查询关联对象数", "1"));
        server.verify();
    }

    static Stream<org.junit.jupiter.params.provider.Arguments> allowedTypes() {
        return Stream.of(org.junit.jupiter.params.provider.Arguments.of("Product", "PR03", "Product_Report", "P.1"),
                org.junit.jupiter.params.provider.Arguments.of("Process", "PC03", "Process_Report", "P.1"),
                org.junit.jupiter.params.provider.Arguments.of("Route", "PC02", "Route_Report", "R.1"),
                org.junit.jupiter.params.provider.Arguments.of("Step", "PC01", "Step_Report", "S.1"),
                org.junit.jupiter.params.provider.Arguments.of("Equipment", "EQ01", "Equipment_Report", "EQ"),
                org.junit.jupiter.params.provider.Arguments.of("Logical Recipe", "EQ10", "Logical_Recipe_Report",
                        "L.2"),
                org.junit.jupiter.params.provider.Arguments.of("Machine Recipe", "EQ11", "Machine_Recipe_Report",
                        "N.R.2"),
                org.junit.jupiter.params.provider.Arguments.of("EDC Plan", "EQ12", "EDC_Plan_Report", "PLAN"),
                org.junit.jupiter.params.provider.Arguments.of("EDC Specifications", "EQ13",
                        "EDC_Specifications_Report", "SPEC"),
                org.junit.jupiter.params.provider.Arguments.of("Change Notice", "CN", "Change_Notice_Report",
                        "CN-OTHER"));
    }

    @Test
    void reportRootIdentifierMustBeAStringEvenWhenNumericTextMatchesTheRequestedIdent() {
        parent();
        contents(List.of(binding("Equipment", "42")));
        var body = report("42");
        body.put("ident", 42);
        related("EQ01", "Equipment_Report", "42", body);
        assertThatThrownBy(this::execute).isInstanceOf(IllegalStateException.class);
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = { "absent", "null", "empty", "same-class" })
    void optionalLeafFieldsRemainOptionalWithoutExpandingNestedReferences(String kind) {
        var content = binding("Step", "S.1");
        content.put("description", null);
        content.put("objState", null);
        content.put("objActiveState", null);
        parent();
        contents(List.of(content));
        var node = new LinkedHashMap<String, Object>();
        node.put("label", "R.1");
        if (kind.equals("null")) {
            node.put("active", null);
            node.put("reserve", null);
            node.put("obsolete", null);
            node.put("classId", null);
            node.put("relatedReportChildrenList", null);
            node.put("curSetupState", null);
        }
        if (kind.equals("empty"))
            node.put("relatedReportChildrenList", List.of());
        if (kind.equals("same-class"))
            node.put("classId", "PC02");
        related("PC01", "Step_Report", "S.1", withTree(tree("PC02", List.of(node))));
        var row = section(detail(execute()), "被谁引用（InUsed 影响面）").rows().getFirst();
        assertThat(row).containsEntry("targetIdent", "R.1")
            .containsEntry("active", null)
            .containsEntry("curSetupState", "");
        server.verify();
    }

    @Test
    void lastScopeSharesTheSameRecordBudgetAndUsesActualLeafCount() {
        parent();
        contents(List.of(binding("Step", "S.1")));
        var body = report("S.1");
        body.put("inUsedProductionRelatedReport", tree("PC02", List.of(leaf("R.1"))));
        body.put("usingRelatedReport", tree("PC02", List.of(leaf("R.2"))));
        related("PC01", "Step_Report", "S.1", body);
        var detail = detail(execute());
        assertThat(section(detail, "被谁引用（InUsed 影响面）").rows().getFirst()).containsEntry("scope", "生产视图");
        assertThat(section(detail, "依赖对象（Using 上游依赖）").rows().getFirst()).containsEntry("scope", "当前视图");
        assertThat(detail.fields()).contains(new MdsDetailProjections.Field("关联记录总数", "2"));
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = { "null-groups", "scalar-groups", "null-group", "null-leaf", "missing-label",
            "nested-scalar", "oversized-groups", "cross-direction-limit" })
    void additionalTreeShapeAndCombinedDirectionLimitsFailClosed(String kind) {
        parent();
        contents(List.of(binding("Step", "S.1")));
        var body = report("S.1");
        Object tree = switch (kind) {
            case "null-groups" -> java.util.Collections.singletonMap("relatedReportChildrenList", null);
            case "scalar-groups" -> Map.of("relatedReportChildrenList", 42);
            case "null-group" -> Map.of("relatedReportChildrenList", java.util.Arrays.asList((Object) null));
            case "null-leaf" -> tree("PC01", java.util.Arrays.asList((Object) null));
            case "missing-label" -> tree("PC01", List.of(Map.of()));
            case "nested-scalar" -> tree("PC01", List.of(Map.of("label", "S.2", "relatedReportChildrenList", 42)));
            case "oversized-groups" -> Map.of("relatedReportChildrenList",
                    IntStream.range(0, 201)
                        .mapToObj(i -> Map.of("classId", "PC01", "relatedReportChildrenList", List.of()))
                        .toList());
            default -> tree("PC01", IntStream.range(0, 200).mapToObj(i -> leaf("S." + i)).toList());
        };
        body.put("usingRelatedReport", tree);
        if (kind.equals("cross-direction-limit"))
            body.put("inUsedProductionRelatedReport", tree("PC02", List.of(leaf("R.1"))));
        related("PC01", "Step_Report", "S.1", body);
        assertThatThrownBy(this::execute).isInstanceOf(IllegalStateException.class);
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = { "parent-denied", "contents-denied", "report-business-error" })
    void eachFailureStageStopsWithoutReturningPartialData(String stage) {
        var error = withSuccess("{\"code\":" + (stage.equals("report-business-error") ? 500 : 403) + "}",
                MediaType.APPLICATION_JSON);
        if (stage.equals("parent-denied")) {
            expect("/api/CN/SvcGetObjectInfo", "Change_Notice_Search", Map.of("ident", CN, "productionDataFlag", false),
                    error);
        }
        else {
            parent();
            if (stage.equals("contents-denied"))
                expect("/api/CN/SvcGetCnContents", "Change_Notice_Search",
                        Map.of("ident", CN, "productionDataFlag", false), error);
            else {
                contents(List.of(binding("Step", "S.1")));
                expect("/api/PC01/SvcRelatedObject", "Step_Report", Map.of("ident", "S.1"), error);
            }
        }
        assertThatThrownBy(this::execute).isInstanceOf(
                stage.equals("report-business-error") ? IllegalStateException.class : MdsQueries.QueryDenied.class);
        server.verify();
    }

    private static Map<String, Object> binding(String type, String ident) {
        return new LinkedHashMap<>(
                Map.of("changeNoticeId", CN, "className", type, "objIdent", ident, "description", "public"));
    }

    private static Map<String, Object> leaf(String ident) {
        return Map.of("label", ident, "curSetupState", "Deployed", "active", true, "reserve", false, "obsolete", false,
                "originIdent", "private-origin", "snapshot", "private-snapshot", "operator", "private-operator");
    }

    private static Map<String, Object> tree(String type, List<?> leaves) {
        return Map.of("relatedReportChildrenList",
                List.of(Map.of("classId", type, "count", 9999, "relatedReportChildrenList", leaves)));
    }

    private static Map<String, Object> report(String ident) {
        var tree = Map.of("relatedReportChildrenList", List.of());
        return new LinkedHashMap<>(Map.of("ident", ident, "usingRelatedReport", tree, "usingProductionRelatedReport",
                tree, "inUsedRelatedReport", tree, "inUsedProductionRelatedReport", tree));
    }

    private static Map<String, Object> withTree(Object tree) {
        var body = report("S.1");
        body.put("inUsedRelatedReport", tree);
        return body;
    }

    private MdsBusinessQuery business() {
        return new MdsBusinessQuery(new MdsQueries(http.build()),
                (catalog, message, history) -> ProposalFixtures.targeted(CAPABILITY, Map.of("ident", CN)));
    }

    private AgentQueryResult<?> execute() {
        return execute(new MdsQueries(http.build()));
    }

    private AgentQueryResult<?> execute(MdsQueries queries) {
        return MdsCapabilityCatalog.assemble(queries)
            .exposedExecutor(Set.of(CAPABILITY))
            .execute(new BusinessQueryCatalog.Plan(CAPABILITY, Map.of("ident", CN)), this::credential);
    }

    private static MdsDetailProjections.DetailOverview detail(AgentQueryResult<?> result) {
        return (MdsDetailProjections.DetailOverview) result.rows().getFirst();
    }

    private static MdsDetailProjections.DetailSection section(MdsDetailProjections.DetailOverview detail,
            String title) {
        return detail.sections().stream().filter(s -> s.title().equals(title)).findFirst().orElseThrow();
    }

    private String credential() {
        issued.incrementAndGet();
        return "cn-impact-user-token";
    }

    private ResponseCreator response(Object body) {
        var envelope = new LinkedHashMap<String, Object>();
        envelope.put("code", 0);
        envelope.put("body", body);
        return withSuccess(json.writeValueAsString(envelope), MediaType.APPLICATION_JSON);
    }

    private void parent() {
        expect("/api/CN/SvcGetObjectInfo", "Change_Notice_Search", Map.of("ident", CN, "productionDataFlag", false),
                response(Map.of("ident", CN, "description", "change", "curSetupState", "Created")));
    }

    private void contents(Object body) {
        expect("/api/CN/SvcGetCnContents", "Change_Notice_Search", Map.of("ident", CN, "productionDataFlag", false),
                response(body));
    }

    private void related(String type, String permission, String ident, Object body) {
        expect("/api/" + type + "/SvcRelatedObject", permission, Map.of("ident", ident), response(body));
    }

    private void expect(String endpoint, String permission, Map<String, ?> args, ResponseCreator response) {
        server.expect(requestTo("http://mds.test" + endpoint))
            .andExpect(header("Authorization", "Bearer cn-impact-user-token"))
            .andExpect(header("MPERM_OP_ID", permission))
            .andExpect(content().json(json.writeValueAsString(args)))
            .andRespond(response);
    }

}
