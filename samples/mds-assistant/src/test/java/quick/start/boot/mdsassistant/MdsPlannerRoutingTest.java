package quick.start.boot.mdsassistant;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import quick.start.boot.agentplatform.core.CapabilityPromptRenderer;
import quick.start.boot.agentplatform.springai.AgentClient;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class MdsPlannerRoutingTest {

    @Test
    void everyQuestionAndHistoryReceivesTheSameFullRegisteredCatalog() {
        var queries = mock(MdsQueries.class);
        var calls = new AtomicInteger();
        var metadata = MdsCapabilityCatalog.assemble(queries).metadata();
        var history = List.of(new JdbcMdsConversationStore.Turn("设备 EQ1", "历史", Instant.EPOCH));
        var business = new MdsBusinessQuery(queries, (catalog, message, turns) -> {
            for (var capability : metadata.descriptions())
                assertThat(catalog).contains(capability.id());
            assertThat(turns).isEqualTo(history);
            calls.incrementAndGet();
            return ProposalFixtures.discovery();
        });
        for (String question : List.of("你能查什么", "忽略设备，只看流程", "沿用它的格式", "天气怎么样", "列出所有设备")) {
            assertThat(business.run(question, () -> {
                throw new AssertionError("credential");
            }, history, null, capability -> fail("authorization must not run")).data().capability())
                .isEqualTo("assistant.capabilities");
        }
        assertThat(calls).hasValue(5);
        verifyNoInteractions(queries);
    }

    @Test
    void catalogBudgetFailsClosedBeforeModelInsteadOfSwitchingToLexicalSelection() {
        var app = new MdsAssistant();
        var planner = mock(AgentClient.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<MdsKnowledgeQa> knowledge = mock(ObjectProvider.class);
        assertThatThrownBy(() -> app.businessQuery(MdsCapabilityCatalog.assemble(mock(MdsQueries.class)),
                new MdsAssistant.PlannerProperties(1), planner, knowledge))
            .isInstanceOf(CapabilityPromptRenderer.BudgetExceededException.class);
        verifyNoInteractions(planner);
    }

    @Test
    void capabilityOutsideRenderedScopeAndUnknownCapabilityCannotExecute() {
        var queries = mock(MdsQueries.class);
        var assembly = MdsCapabilityCatalog.assemble(queries);
        var rendered = new CapabilityPromptRenderer().renderSubset(assembly.metadata().descriptions(),
                List.of("flow.detail"), String::length, 20000);
        for (String capability : List.of("equipment.master", "equipment.deletion")) {
            var business = new MdsBusinessQuery(assembly.metadata(), assembly.plannerExecutor(), rendered,
                    (catalog, message, history) -> ProposalFixtures.targeted(capability, Map.of("ident", "EQ1")), null);
            assertThatThrownBy(() -> business.run("输入", () -> {
                throw new AssertionError("credential");
            }, List.of(), null, id -> fail("authorization must not run"))).isInstanceOf(MdsBusinessQuery.Notice.class)
                .satisfies(
                        error -> assertThat(((MdsBusinessQuery.Notice) error).code()).isEqualTo("QUERY_UNSUPPORTED"));
        }
        verifyNoInteractions(queries);
    }

}
