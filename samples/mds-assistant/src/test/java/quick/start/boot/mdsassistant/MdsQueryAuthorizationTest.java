package quick.start.boot.mdsassistant;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import quick.start.boot.agentplatform.core.AgentQueryResult;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class MdsQueryAuthorizationTest {

    private final MdsQueries queries = mock(MdsQueries.class);

    private final AtomicInteger issued = new AtomicInteger();

    @Test
    void exposedExecutorRejectsDomainInvalidIdentifiersBeforeCredentials() {
        var exposed = MdsCapabilityCatalog.assemble(queries).exposedExecutor(java.util.Set.of("lrcp.detail"));
        assertThatThrownBy(
                () -> exposed.execute(new quick.start.boot.agentplatform.core.BusinessQueryCatalog.Plan("lrcp.detail",
                        Map.of("ident", "LRCP.1")), this::credential))
            .isInstanceOf(MdsObjectType.InvalidIdentException.class);
        assertThat(issued).hasValue(0);
        verifyNoInteractions(queries);
    }

    @Test
    void normalizedParametersReachDomainValidationAndExecution() {
        var business = new MdsBusinessQuery(queries,
                (catalog, message, history) -> ProposalFixtures.targeted("equipment.master", Map.of("ident", " EQ1 ")));
        when(queries.equipment("token", "EQ1"))
            .thenReturn(new AgentQueryResult<>(0, List.of(), "source", "equipment.master", "table"));
        business.run("输入", () -> "token", List.of(), null, capability -> {
        });
        verify(queries).equipment("token", "EQ1");
    }

    @Test
    void deniedCapabilityDoesNotIssueCredentialsOrCallMds() {
        var business = new MdsBusinessQuery(queries,
                (catalog, message, history) -> ProposalFixtures.targeted("equipment.master", Map.of("ident", "EQ1")));
        assertThatThrownBy(() -> business.run("输入", this::credential, List.of(), null, capability -> {
            assertThat(capability).isEqualTo("equipment.master");
            throw new SecurityException("not granted");
        })).isInstanceOf(SecurityException.class);
        assertThat(issued).hasValue(0);
        verifyNoInteractions(queries);
    }

    @Test
    void missingTargetNeverBecomesGlobalAndCodeNeverCompletesItFromHistory() {
        var turns = List.of(new JdbcMdsConversationStore.Turn("设备 EQ1 的主数据", "历史回答", Instant.EPOCH));
        for (String capability : List.of("flow.latest", "equipment.master")) {
            var business = new MdsBusinessQuery(queries,
                    (catalog, message, history) -> ProposalFixtures.targeted(capability, Map.of()));
            assertThatThrownBy(
                    () -> business.run("继续", this::credential, turns, null, id -> fail("authorization must not run")))
                .isInstanceOf(MdsBusinessQuery.Notice.class)
                .satisfies(error -> assertThat(((MdsBusinessQuery.Notice) error).code()).isEqualTo("QUERY_CLARIFY"));
        }
        assertThat(issued).hasValue(0);
        verifyNoInteractions(queries);
    }

    @Test
    void globalProposalsRequireValidExplicitPaginationAndAreClosedWithoutABoundedBackend() {
        for (String capability : List.of("flow.latest", "equipment.master")) {
            var business = new MdsBusinessQuery(queries, (catalog, message, history) -> ProposalFixtures
                .global(capability, new MdsBusinessQuery.Page(0, 20)));
            assertThatThrownBy(() -> business.run("全局", this::credential, List.of(), null,
                    id -> fail("authorization must not run")))
                .isInstanceOf(MdsBusinessQuery.Notice.class)
                .satisfies(
                        error -> assertThat(((MdsBusinessQuery.Notice) error).code()).isEqualTo("QUERY_SCOPE_DENIED"));
        }
        assertThat(issued).hasValue(0);
        verifyNoInteractions(queries);
    }

    @Test
    void malformedPaginationCannotBeSilentlyClampedOrDefaulted() {
        var pages = new MdsBusinessQuery.Page[] { null, new MdsBusinessQuery.Page(null, 20),
                new MdsBusinessQuery.Page(0, null), new MdsBusinessQuery.Page(-1, 20),
                new MdsBusinessQuery.Page(1001, 20), new MdsBusinessQuery.Page(0, 0), new MdsBusinessQuery.Page(0, 21),
                new MdsBusinessQuery.Page(Integer.MAX_VALUE, Integer.MAX_VALUE) };
        for (var page : pages) {
            var business = new MdsBusinessQuery(queries,
                    (catalog, message, history) -> ProposalFixtures.global("flow.latest", page));
            assertThatThrownBy(() -> business.run("全局", this::credential, List.of(), null,
                    id -> fail("authorization must not run")))
                .isInstanceOf(MdsBusinessQuery.Notice.class)
                .satisfies(error -> assertThat(((MdsBusinessQuery.Notice) error).code()).isEqualTo("QUERY_CLARIFY"));
        }
        assertThat(issued).hasValue(0);
        verifyNoInteractions(queries);
    }

    @Test
    void validPlanUsesTheAuthorizedCredentialAndPassesTheExactTarget() {
        var authorized = new AtomicInteger();
        when(queries.equipment("user", "EQ1"))
            .thenReturn(new AgentQueryResult<>(0, List.of(), "MDS", "equipment.master", "table"));
        var business = new MdsBusinessQuery(queries,
                (catalog, message, history) -> ProposalFixtures.targeted("equipment.master", Map.of("ident", "EQ1")));
        var reply = business.run("由模型解释", () -> {
            assertThat(authorized).hasValue(1);
            return credential();
        }, List.of(), null, capability -> authorized.incrementAndGet());
        assertThat(reply.data().capability()).isEqualTo("equipment.master");
        verify(queries).equipment("user", "EQ1");
        assertThat(issued).hasValue(1);
    }

    private String credential() {
        issued.incrementAndGet();
        return "user";
    }

}
