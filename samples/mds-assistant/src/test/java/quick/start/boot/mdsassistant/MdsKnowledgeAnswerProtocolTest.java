package quick.start.boot.mdsassistant;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.assertj.core.api.Assertions.*;

class MdsKnowledgeAnswerProtocolTest {

    @Test
    void explicitNoEvidenceIsAnOutcomeEvenWhenTheRetrieverReturnedDocuments() {
        var response = MdsKnowledgeAnswerProtocol.convert("{\"status\":\"NO_EVIDENCE\",\"answer\":\"\"}");
        assertThat(response.status()).isEqualTo(MdsKnowledgeAnswerProtocol.Status.NO_EVIDENCE);
        assertThat(response.answer()).isEmpty();
    }

    @Test
    void groundedAnswerIsNotClassifiedFromItsNaturalLanguageWording() {
        String answer = "系统的 NO_EVIDENCE 状态不代表员工年假或差旅标准 [1]。";
        var response = MdsKnowledgeAnswerProtocol.convert(MdsKnowledgeQaTest.grounded(answer));
        assertThat(response.status()).isEqualTo(MdsKnowledgeAnswerProtocol.Status.GROUNDED);
        assertThat(response.answer()).isEqualTo(answer);
    }

    @ParameterizedTest
    @ValueSource(strings = { "{}", "null", "[]", "plain text [1]",
            "{\"status\":\"NO_EVIDENCE\",\"answer\":\"invented [1]\"}", "{\"status\":\"GROUNDED\",\"answer\":null}",
            "{\"status\":true,\"answer\":\"[1]\"}", "{\"status\":\"OTHER\",\"answer\":\"[1]\"}",
            "{\"status\":\"GROUNDED\",\"answer\":\"[1]\",\"extra\":0}",
            "{\"status\":\"GROUNDED\",\"status\":\"NO_EVIDENCE\",\"answer\":\"\"}",
            "{\"status\":\"NO_EVIDENCE\",\"answer\":\"\"} {}" })
    void malformedOrMixedOutcomesFailClosed(String source) {
        assertThatThrownBy(() -> MdsKnowledgeAnswerProtocol.convert(source)).isInstanceOf(RuntimeException.class);
    }

    @Test
    void returnedSchemaIsDetachedFromTheSharedDefinition() {
        var first = MdsKnowledgeAnswerProtocol.schema();
        first.clear();
        assertThat(MdsKnowledgeAnswerProtocol.schema()).containsKey("oneOf");
    }

}
