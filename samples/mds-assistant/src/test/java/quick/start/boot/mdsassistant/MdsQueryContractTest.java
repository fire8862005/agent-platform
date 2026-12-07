package quick.start.boot.mdsassistant;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import quick.start.boot.agentplatform.core.AgentQueryResult;
import quick.start.boot.agentplatform.core.BusinessQueryCatalog;

import static org.assertj.core.api.Assertions.*;

/** 使用现役目录中不存在的能力验证装配、输入目标与执行边界，避免能力 ID 特判。 */
class MdsQueryContractTest {

    @ParameterizedTest
    @EnumSource(value = MdsQueryContract.Shape.class, names = "RELATED_REPORT", mode = EnumSource.Mode.EXCLUDE)
    void arbitrarySingleTargetContractExecutesAndPublishesItsOwnMetadata(MdsQueryContract.Shape shape) {
        var calls = new ArrayList<String>();
        var id = arbitraryId();
        var result = result(id);
        var contract = MdsQueryContract.targeted(id, "测试详情", shape,
                MdsQueryContract.object(MdsObjectType.EQUIPMENT, "设备 ID"), List.of("测试提示"), (token, ident) -> {
                    calls.add(token + ":" + ident);
                    return result;
                }, (data, ident) -> ident + ":" + data.total());
        var assembly = new MdsCapabilityCatalog.Assembly(List.of(contract), false);
        var issued = new AtomicInteger();
        assertThat(assembly.exposedExecutor(Set.of(id))
            .execute(new BusinessQueryCatalog.Plan(id, Map.of("ident", " EQ_A ")), () -> {
                issued.incrementAndGet();
                return "credential";
            })).isSameAs(result);
        assertThat(issued).hasValue(1);
        assertThat(calls).containsExactly("credential:EQ_A");
        var metadata = assembly.metadata();
        assertThat(metadata.descriptions()).singleElement().satisfies(description -> {
            assertThat(description.id()).isEqualTo(id);
            assertThat(description.description()).isEqualTo("测试详情");
            assertThat(description.routingHints()).containsExactly("测试提示");
            assertThat(description.parameters()).singleElement().satisfies(parameter -> {
                assertThat(parameter.name()).isEqualTo("ident");
                assertThat(parameter.description()).isEqualTo("设备 ID");
                assertThat(parameter.required()).isTrue();
                assertThat(parameter.schema().maxLength()).isEqualTo(128);
            });
        });
        assertThat(metadata.meta(id).shape()).isEqualTo(shape);
        assertThat(metadata.meta(id).kind())
            .isEqualTo(shape == MdsQueryContract.Shape.FIXED_COMPOSITE ? "跨接口组合" : "单项查询");
        assertThat(metadata.meta(id).summarizer().apply(result, "EQ_A")).isEqualTo("EQ_A:1");
        assertThat(metadata.scopeSummary()).contains(id, "1 项");
    }

    @ParameterizedTest
    @CsvSource({ "PRODUCT, P_A.1, false", "PROCESS, PC_A.0, false", "ROUTE, R_A.2, false", "STEP, S_A.3, false",
            "EQUIPMENT, EQ_A, false", "LRCP, L_A, false", "LRCP, L_A.0, false", "LRCP, L_A.2, true",
            "RECIPE, R_A, false", "RECIPE, Space.R_A, false", "RECIPE, Space.R_A.0, false", "RECIPE, Space.R_A.2, true",
            "FAB, F_A, false", "REASON_CODE, Hold.CODE_A, false", "MESSAGE_CODE, Service.0, true",
            "CDA_CODE, TYPE.CODE, false" })
    void arbitraryObjectContractUsesTypeRulesAndPreservesReaderInput(MdsObjectType type, String ident,
            boolean versioned) {
        var calls = new ArrayList<String>();
        var id = arbitraryId();
        var contract = MdsQueryContract.targeted(id, "测试", MdsQueryContract.Shape.OBJECT_DETAIL,
                MdsQueryContract.object(type, "对象标识"), List.of(), (token, value) -> {
                    calls.add(value);
                    return result(id);
                }, (data, value) -> value);
        var assembly = new MdsCapabilityCatalog.Assembly(List.of(contract), versioned);
        assertThat(assembly.exposedExecutor(Set.of(id))
            .execute(new BusinessQueryCatalog.Plan(id, Map.of("ident", ident)), () -> "token")
            .capability()).isEqualTo(id);
        assertThat(calls).containsExactly(ident);
    }

    @Test
    void versionSetIdentifierAcceptsPlainIdWithoutTreatingItAsOneVersion() {
        var calls = new ArrayList<String>();
        var id = arbitraryId();
        var contract = MdsQueryContract.targeted(id, "版本集", MdsQueryContract.Shape.OBJECT_LIST,
                MdsQueryContract.identifier("流程 ID"), List.of(), (token, value) -> {
                    calls.add(value);
                    return result(id);
                }, (data, value) -> value);
        var executor = new MdsCapabilityCatalog.Assembly(List.of(contract), false).exposedExecutor(Set.of(id));
        executor.execute(new BusinessQueryCatalog.Plan(id, Map.of("ident", "FLOW_A")), () -> "token");
        assertThat(calls).containsExactly("FLOW_A");
        assertThatThrownBy(
                () -> executor.execute(new BusinessQueryCatalog.Plan(id, Map.of("ident", "FLOW_A.0")), () -> {
                    throw new AssertionError("credentials");
                }))
            .isInstanceOf(BusinessQueryCatalog.InvalidPlan.class);
        assertThat(calls).containsExactly("FLOW_A");
    }

    @ParameterizedTest
    @CsvSource({ "product, P_A.1", "process, PC_A.0", "route, R_A.2", "step, S_A.3", "equipment, EQ_A", "lrcp, L_A.0",
            "recipe, Space.R_A.0", "edc_plan, PLAN_A", "edc_spec, SPEC_A", "cn, CN_A" })
    void arbitraryRelatedContractResolvesTheSelectedType(String type, String ident) {
        var calls = new ArrayList<Map<String, String>>();
        var id = arbitraryId();
        var contract = MdsQueryContract.related(id, "关联", MdsQueryContract.relatedTarget("对象类型", "对象标识"),
                List.of("关联查询"), (token, arguments) -> {
                    calls.add(arguments);
                    return result(id);
                }, (data, value) -> value);
        var assembly = new MdsCapabilityCatalog.Assembly(List.of(contract), false);
        var arguments = Map.of("objectType", type, "ident", ident);
        assertThat(assembly.exposedExecutor(Set.of(id))
            .execute(new BusinessQueryCatalog.Plan(id, arguments), () -> "token")
            .capability()).isEqualTo(id);
        assertThat(calls).containsExactly(arguments);
        assertThat(assembly.metadata().meta(id).shape()).isEqualTo(MdsQueryContract.Shape.RELATED_REPORT);
        assertThat(assembly.metadata().meta(id).kind()).isEqualTo("横向通用");
    }

    @ParameterizedTest
    @CsvSource({ "PRODUCT, P_A", "PROCESS, PC_A", "ROUTE, R_A", "STEP, S_A", "EQUIPMENT, EQ_A.0", "LRCP, L_A.1",
            "RECIPE, Space.R_A.1", "RECIPE, R_A.1", "FAB, F_A.0", "REASON_CODE, CODE", "MESSAGE_CODE, A.B.C",
            "CDA_CODE, A." })
    void objectAndRelatedContractsRejectInvalidTypeSpecificIdentifiersBeforeSideEffects(MdsObjectType type,
            String ident) {
        var issued = new AtomicInteger();
        var calls = new AtomicInteger();
        var id = arbitraryId();
        var single = MdsQueryContract.targeted(id, "测试", MdsQueryContract.Shape.OBJECT_DETAIL,
                MdsQueryContract.object(type, "标识"), List.of(), (token, value) -> {
                    calls.incrementAndGet();
                    return result(id);
                }, (data, value) -> value);
        var relatedId = arbitraryId();
        var related = MdsQueryContract.related(relatedId, "关联", MdsQueryContract.relatedTarget("类型", "标识"), List.of(),
                (token, arguments) -> {
                    calls.incrementAndGet();
                    return result(relatedId);
                }, (data, value) -> value);
        var executor = new MdsCapabilityCatalog.Assembly(List.of(single, related), false)
            .exposedExecutor(Set.of(id, relatedId));
        assertThatThrownBy(() -> executor.execute(new BusinessQueryCatalog.Plan(id, Map.of("ident", ident)), () -> {
            issued.incrementAndGet();
            return "token";
        })).isInstanceOfAny(BusinessQueryCatalog.InvalidPlan.class, MdsObjectType.InvalidIdentException.class);
        assertThatThrownBy(() -> executor
            .execute(new BusinessQueryCatalog.Plan(relatedId, Map.of("objectType", type.key(), "ident", ident)), () -> {
                issued.incrementAndGet();
                return "token";
            })).isInstanceOfAny(BusinessQueryCatalog.InvalidPlan.class, MdsObjectType.InvalidIdentException.class);
        assertThat(issued).hasValue(0);
        assertThat(calls).hasValue(0);
    }

    @Test
    void unknownOrUnexposedContractCannotIssueCredentialsOrExecute() {
        var calls = new AtomicInteger();
        var id = arbitraryId();
        var contract = MdsQueryContract.targeted(id, "测试", MdsQueryContract.Shape.OBJECT_DETAIL,
                MdsQueryContract.object(MdsObjectType.EQUIPMENT, "标识"), List.of(), (token, value) -> {
                    calls.incrementAndGet();
                    return result(id);
                }, (data, value) -> value);
        var executor = new MdsCapabilityCatalog.Assembly(List.of(contract), false).exposedExecutor(Set.of());
        for (var candidate : List.of(id, arbitraryId())) {
            assertThatThrownBy(
                    () -> executor.execute(new BusinessQueryCatalog.Plan(candidate, Map.of("ident", "EQ_A")), () -> {
                        throw new AssertionError("credentials");
                    }))
                .isInstanceOfSatisfying(BusinessQueryCatalog.InvalidPlan.class,
                        error -> assertThat(error.code()).isEqualTo("UNKNOWN_CAPABILITY"));
        }
        assertThat(calls).hasValue(0);
    }

    @Test
    void relatedReportCannotBeBoundToSingleTarget() {
        assertThatIllegalArgumentException().isThrownBy(() -> MdsQueryContract.targeted(arbitraryId(), "错误形态",
                MdsQueryContract.Shape.RELATED_REPORT, MdsQueryContract.identifier("标识"), List.of(),
                (token, ident) -> result("unused"), (data, ident) -> ident));
    }

    @Test
    void lrcpSummaryUsesCanonicalResponseIdentityAndFallsBackOnlyWhenNoDetailIsAvailable() {
        var metadata = MdsCapabilityCatalog.assemble(org.mockito.Mockito.mock(MdsQueries.class)).metadata();
        var summary = metadata.meta(MdsCapabilityCatalog.LRCP_DETAIL).summarizer();
        var detail = new MdsDetailProjections.DetailOverview("L_A.0", List.of(), List.of(), List.of());
        assertThat(summary.apply(new AgentQueryResult<>(1, List.of(detail), "test"), "L_A")).contains("L_A.0");
        assertThat(summary.apply(new AgentQueryResult<>(0, List.of(), "test"), "L_A")).contains("L_A")
            .doesNotContain("L_A.0");
        assertThat(summary.apply(new AgentQueryResult<>(1, List.of("unexpected"), "test"), "L_A")).contains("L_A")
            .doesNotContain("L_A.0");
    }

    private static String arbitraryId() {
        return "synthetic." + UUID.randomUUID();
    }

    private static AgentQueryResult<String> result(String id) {
        return new AgentQueryResult<>(1, List.of("payload"), "test", id, "table");
    }

}
