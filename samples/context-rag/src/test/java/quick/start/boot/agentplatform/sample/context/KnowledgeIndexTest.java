package quick.start.boot.agentplatform.sample.context;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import static org.assertj.core.api.Assertions.*;

class KnowledgeIndexTest {

    private static final KnowledgeIndex.Scope CURRENT = new KnowledgeIndex.Scope("tenant-a", "v2");

    @Test
    void embedsChunksAndFiltersTenantAndVersionBeforeReturningHits() {
        var embeddings = new LexicalEmbeddings();
        var index = index(embeddings);
        var hits = index.retrieve("memory", CURRENT);
        assertThat(hits).isNotEmpty().allSatisfy(document -> {
            assertThat(document.getMetadata()).containsEntry("tenant", "tenant-a").containsEntry("version", "v2");
            assertThat(document.getText()).doesNotContain("secret", "obsolete");
        });
        assertThat(hits.getFirst().getMetadata()).containsEntry("source", "memory-guide");
        assertThat(embeddings.calls).hasValueGreaterThan(4);
        assertThat(index.retrieve("unknown", CURRENT)).isEmpty();
        assertThat(index.retrieve("memory", new KnowledgeIndex.Scope("tenant-a' || tenant == 'tenant-b", "v2")))
            .isEmpty();
    }

    @Test
    void nativeRagReceivesActualHitsAndReturnsOnlyTheirProvenance() {
        var index = index(new LexicalEmbeddings());
        ChatModel model = prompt -> {
            assertThat(prompt.getContents()).contains("RAG reference material").doesNotContain("secret", "obsolete");
            return new ChatResponse(List.of(new Generation(new AssistantMessage("answer from references"))));
        };
        var service = new RagAnswerService(ChatClient.builder(model).build(), index);
        var answer = service.answer(new RagAnswerService.Question(CURRENT, "rag"));
        assertThat(answer.text()).isEqualTo("answer from references");
        assertThat(answer.retrievedSources()).isNotEmpty().allSatisfy(source -> {
            assertThat(source.sourceId()).isEqualTo("rag-guide");
            assertThat(source.version()).isEqualTo("v2");
            assertThat(source.chunkId()).isNotBlank();
        });
    }

    @Test
    void emptyRetrievalDoesNotAskTheModelToInventAnAnswer() {
        ChatModel forbidden = prompt -> {
            throw new AssertionError("model must not run");
        };
        var service = new RagAnswerService(ChatClient.builder(forbidden).build(), index(new LexicalEmbeddings()));
        var answer = service.answer(new RagAnswerService.Question(CURRENT, "unknown"));
        assertThat(answer.text()).contains("未找到");
        assertThat(answer.retrievedSources()).isEmpty();
    }

    @Test
    void evaluatesRecallAndReciprocalRankOnALabeledRetrievalSet() {
        var index = index(new LexicalEmbeddings());
        var cases = List.of(new EvaluationCase("memory", "memory-guide"), new EvaluationCase("rag", "rag-guide"));
        double recall = 0;
        double reciprocalRank = 0;
        for (var test : cases) {
            var rankedSources = index.retrieve(test.question(), CURRENT)
                .stream()
                .map(document -> document.getMetadata().get("source").toString())
                .distinct()
                .toList();
            int rank = rankedSources.indexOf(test.expectedSource());
            if (rank >= 0) {
                recall += 1;
                reciprocalRank += 1.0 / (rank + 1);
            }
        }
        assertThat(recall / cases.size()).isEqualTo(1);
        assertThat(reciprocalRank / cases.size()).isEqualTo(1);
    }

    @Test
    void rejectsDuplicateSourceVersionsAndBlankScopeBeforeEmbedding() {
        var embeddings = new LexicalEmbeddings();
        var source = new KnowledgeIndex.Source(CURRENT, "same-source", "memory");
        assertThatThrownBy(() -> new KnowledgeIndex(embeddings, List.of(source, source)))
            .hasMessageContaining("duplicate knowledge source");
        assertThat(embeddings.calls).hasValue(0);
        assertThatThrownBy(() -> new KnowledgeIndex.Scope("", "v1")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new KnowledgeIndex.Source(CURRENT, "source", " "))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> index(embeddings).retrieve(" ", CURRENT)).hasMessageContaining("question is blank");
    }

    private KnowledgeIndex index(LexicalEmbeddings embeddings) {
        return new KnowledgeIndex(embeddings, List.of(
                new KnowledgeIndex.Source(CURRENT, "memory-guide", "memory retention. ".repeat(200)),
                new KnowledgeIndex.Source(CURRENT, "rag-guide", "RAG reference material has source and version."),
                new KnowledgeIndex.Source(new KnowledgeIndex.Scope("tenant-a", "v1"), "old-guide", "memory obsolete"),
                new KnowledgeIndex.Source(new KnowledgeIndex.Scope("tenant-b", "v2"), "private-guide",
                        "memory secret")));
    }

    private record EvaluationCase(String question, String expectedSource) {
    }

    /** 仅验证向量检索接线；不能用它的得分声称真实 embedding 模型的质量。 */
    static final class LexicalEmbeddings implements EmbeddingModel {

        private final AtomicInteger calls = new AtomicInteger();

        public float[] embed(Document document) {
            return vector(document.getText());
        }

        public EmbeddingResponse call(EmbeddingRequest request) {
            return new EmbeddingResponse(java.util.stream.IntStream.range(0, request.getInstructions().size())
                .mapToObj(index -> new Embedding(vector(request.getInstructions().get(index)), index))
                .toList());
        }

        private float[] vector(String text) {
            calls.incrementAndGet();
            String lower = text.toLowerCase(Locale.ROOT);
            return new float[] { lower.contains("memory") ? 1 : 0, lower.contains("rag") ? 1 : 0,
                    lower.contains("unknown") ? 1 : 0 };
        }

    }

}
