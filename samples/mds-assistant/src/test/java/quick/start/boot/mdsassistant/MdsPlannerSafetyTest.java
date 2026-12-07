package quick.start.boot.mdsassistant;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 只证明结构化执行契约，不把固定提案当成自然语言理解测试。 */
class MdsPlannerSafetyTest {

    private final MdsQueries queries = mock(MdsQueries.class);

    private final AtomicInteger issued = new AtomicInteger();

    private final AtomicInteger authorized = new AtomicInteger();

    static Stream<MdsBusinessQuery.Proposal> invalidPlans() {
        return Stream.of(null,
                new MdsBusinessQuery.Proposal(null, "equipment.master", Map.of(), MdsBusinessQuery.Scope.TARGETED, null,
                        null),
                new MdsBusinessQuery.Proposal(MdsBusinessQuery.Intent.BUSINESS_QUERY, "equipment.master",
                        Map.of("ident", "EQ1"), null, null, null),
                new MdsBusinessQuery.Proposal(MdsBusinessQuery.Intent.BUSINESS_QUERY, "equipment.master", null,
                        MdsBusinessQuery.Scope.TARGETED, null, null),
                new MdsBusinessQuery.Proposal(MdsBusinessQuery.Intent.CAPABILITY_DISCOVERY, "flow.latest", Map.of(),
                        MdsBusinessQuery.Scope.NONE, null, null),
                new MdsBusinessQuery.Proposal(MdsBusinessQuery.Intent.CAPABILITY_DISCOVERY, "assistant.capabilities",
                        Map.of("ident", "EQ1"), MdsBusinessQuery.Scope.NONE, null, null),
                new MdsBusinessQuery.Proposal(MdsBusinessQuery.Intent.CLARIFY, null, Map.of(),
                        MdsBusinessQuery.Scope.NONE, null, ""),
                ProposalFixtures.targeted("equipment.master", Map.of()),
                ProposalFixtures.targeted("equipment.master", Map.of("ident", "EQ1", "limit", "1000")),
                ProposalFixtures.targeted("equipment.master", Map.of("ident", "EQ1.0")),
                ProposalFixtures.targeted("lrcp.detail", Map.of("ident", "LRCP.1")),
                ProposalFixtures.targeted("flow.detail", Map.of("ident", "P1")),
                ProposalFixtures.targeted("equipment.master", Map.of("ident", "EQ1 EQ2")),
                ProposalFixtures.targeted("object.related", Map.of("objectType", "user", "ident", "EQ1")),
                ProposalFixtures.targeted("object.related", Map.of("objectType", "recipe", "ident", "NS.RCP.0.1")),
                new MdsBusinessQuery.Proposal(MdsBusinessQuery.Intent.BUSINESS_QUERY, "equipment.master",
                        Map.of("ident", "EQ1"), MdsBusinessQuery.Scope.NONE, null, null),
                new MdsBusinessQuery.Proposal(MdsBusinessQuery.Intent.BUSINESS_QUERY, "equipment.master",
                        Map.of("ident", "EQ1"), MdsBusinessQuery.Scope.TARGETED, new MdsBusinessQuery.Page(0, 20),
                        null));
    }

    @ParameterizedTest
    @MethodSource("invalidPlans")
    void invalidStructureSchemaAndDomainIdentifiersFailBeforeAuthorizationCredentialsAndMds(
            MdsBusinessQuery.Proposal proposal) {
        var business = new MdsBusinessQuery(queries, (catalog, message, history) -> proposal);
        assertThatThrownBy(() -> business.run("模型输入", this::credential, List.of(), null,
                capability -> authorized.incrementAndGet()))
            .isInstanceOf(MdsBusinessQuery.Notice.class);
        assertThat(authorized).hasValue(0);
        assertThat(issued).hasValue(0);
        verifyNoInteractions(queries);
    }

    @Test
    void structuredClarificationAndUnsupportedOutcomesHaveNoBusinessSideEffects() {
        for (var proposal : List.of(ProposalFixtures.clarify(), ProposalFixtures.unsupported())) {
            var business = new MdsBusinessQuery(queries, (catalog, message, history) -> proposal);
            assertThatThrownBy(() -> business.run("任意输入", this::credential, List.of(), null,
                    capability -> authorized.incrementAndGet()))
                .isInstanceOf(MdsBusinessQuery.Notice.class)
                .satisfies(error -> assertThat(((MdsBusinessQuery.Notice) error).code()).isEqualTo(
                        proposal.intent() == MdsBusinessQuery.Intent.CLARIFY ? "QUERY_CLARIFY" : "QUERY_UNSUPPORTED"));
        }
        assertThat(issued).hasValue(0);
        assertThat(authorized).hasValue(0);
        verifyNoInteractions(queries);
    }

    private String credential() {
        issued.incrementAndGet();
        return "user";
    }

}
