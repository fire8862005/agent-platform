package quick.start.boot.mdsassistant;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import quick.start.boot.agentplatform.core.AgentQueryResult;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class MdsProposalBoundaryTest {

    private final MdsQueries queries = mock(MdsQueries.class);

    private final AtomicInteger issued = new AtomicInteger();

    @Test
    void discoveryRejectsUnexpectedArgumentsBeforeAnyCredentialOrBusinessCall() {
        var business = new MdsBusinessQuery(queries,
                (catalog, message, turns) -> new MdsBusinessQuery.Proposal(MdsBusinessQuery.Intent.CAPABILITY_DISCOVERY,
                        "assistant.capabilities", Map.of("ident", "EQ1"), MdsBusinessQuery.Scope.NONE, null, null));
        assertThatThrownBy(() -> business.run("支持哪些能力", this::credential, List.of(), null, capability -> {
        })).isInstanceOf(MdsBusinessQuery.Notice.class);
        assertThat(issued).hasValue(0);
        verifyNoInteractions(queries);
    }

    @Test
    void historyResolutionBelongsToThePlannerAndIsNeverCompletedByCode() {
        var history = List.of(new JdbcMdsConversationStore.Turn("历史数据由模型解释", "EQ1", Instant.EPOCH));
        when(queries.equipment("user", "EQ1"))
            .thenReturn(new AgentQueryResult<>(0, List.of(), "MDS", "equipment.master", "table"));
        var business = new MdsBusinessQuery(queries, (catalog, message, turns) -> {
            assertThat(turns).isEqualTo(history);
            return new MdsBusinessQuery.Proposal(MdsBusinessQuery.Intent.BUSINESS_QUERY, "equipment.master",
                    Map.of("ident", "EQ1"), MdsBusinessQuery.Scope.TARGETED, null, null);
        }, null);
        assertThat(business.run("继续", this::credential, history, null, capability -> {
        }).data().capability()).isEqualTo("equipment.master");
        assertThat(issued).hasValue(1);
    }

    private String credential() {
        issued.incrementAndGet();
        return "user";
    }

}
