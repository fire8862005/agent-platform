package quick.start.boot.agentplatform.springai;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.Query;
import org.springframework.ai.rag.generation.augmentation.QueryAugmenter;
import quick.start.boot.agentplatform.core.EvidenceRecord;
import quick.start.boot.agentplatform.core.RetrievalSource;

import static org.assertj.core.api.Assertions.assertThat;

class RetrievalEvidenceQueryAugmenterTest {

    @Test
    void recordsOnlyDocumentsPassedToTheAugmenterAfterSuccessfulAugmentation() {
        var execution = new AgentRequestContext("rag-test", ignored -> List.of(), new ObjectMapper());
        var retained = new Document("chunk-1", "retained evidence", Map.of("source", "law-v3"));
        var delegate = (QueryAugmenter) (query, documents) -> {
            assertThat(documents).containsExactly(retained);
            return query.mutate().text(query.text() + " with evidence").build();
        };
        var augmenter = new RetrievalEvidenceQueryAugmenter(delegate,
                document -> new RetrievalSource("legal-rag", document.getMetadata().get("source").toString(), "law",
                        document.getId(), "case-law", null, Map.of(), EvidenceRecord.Status.SUCCEEDED, Instant.now(),
                        0));
        var query = new Query("question", List.of(), Map.of(AgentRequestContext.ADVISOR_CONTEXT_KEY, execution));

        var augmented = augmenter.augment(query, List.of(retained));

        assertThat(augmented.text()).isEqualTo("question with evidence");
        assertThat(execution.evidence()).singleElement().satisfies(evidence -> {
            assertThat(evidence).isInstanceOf(RetrievalSource.class);
            var source = (RetrievalSource) evidence;
            assertThat(source.retriever()).isEqualTo("legal-rag");
            assertThat(source.sourceId()).isEqualTo("law-v3");
            assertThat(source.chunkId()).isEqualTo("chunk-1");
            assertThat(source.knowledgeBaseId()).isEqualTo("case-law");
            assertThat(source.retrievedAt()).isNotNull();
        });
    }

    @Test
    void doesNotRecordEvidenceWhenTheDelegateRejectsTheQuery() {
        var execution = new AgentRequestContext("rag-failure", ignored -> List.of(), new ObjectMapper());
        QueryAugmenter delegate = (query, documents) -> {
            throw new IllegalStateException("augmentation failed");
        };
        var augmenter = new RetrievalEvidenceQueryAugmenter(delegate, document -> {
            throw new AssertionError("source mapper must not run");
        });
        var query = new Query("question", List.of(), Map.of(AgentRequestContext.ADVISOR_CONTEXT_KEY, execution));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> augmenter.augment(query, List.of()))
            .hasMessage("augmentation failed");

        assertThat(execution.evidence()).isEmpty();
    }

}
