package quick.start.boot.agentplatform.springai.rag;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.Query;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class RrfDocumentJoinerTest {

    @Test
    void fusesMultiQueryRankingsByRankAndBreaksTiesDeterministically() {
        var docA = Document.builder().id("a").text("alpha").build();
        var docB = Document.builder().id("b").text("beta").build();
        var docC = Document.builder().id("c").text("gamma").build();

        var input = new LinkedHashMap<Query, List<List<Document>>>();
        input.put(new Query("q1"), List.of(List.of(docA, docB)));
        input.put(new Query("q2"), List.of(List.of(docB, docC)));

        var joiner = RrfDocumentJoiner.builder().k(60).maxDocuments(2).build();
        List<Document> result = joiner.join(input);

        // docB appears in both lists (rank 2 + rank 1) so it ranks first.
        // docA (rank 1) and docC (rank 2) -> docA beats docC.
        assertThat(result).extracting(Document::getId).containsExactly("b", "a");
        assertThat(result.getFirst().getScore()).isCloseTo(1.0 / 62 + 1.0 / 61,
                org.assertj.core.data.Offset.offset(1e-9));
        assertThat(result.getFirst().getMetadata()).containsKey(RrfDocumentJoiner.DEFAULT_SCORE_METADATA_KEY);
    }

    @Test
    void aggregatesChildHitsByParentDedupKeyAndRespectsBranchWeights() {
        var child1 = Document.builder().id("c1").text("parent-1-part-1").metadata("parent_id", "p1").build();
        var child2 = Document.builder().id("c2").text("parent-1-part-2").metadata("parent_id", "p1").build();
        var other = Document.builder().id("c3").text("parent-2-part-1").metadata("parent_id", "p2").build();

        var rankings = List.of(new RrfDocumentJoiner.WeightedRanking("bm25", 1.2, List.of(other, child1, child2)),
                new RrfDocumentJoiner.WeightedRanking("vector", 1.0, List.of(child1, other)));

        List<Document> fused = RrfDocumentJoiner.fuse(rankings, 60,
                doc -> String.valueOf(doc.getMetadata().get("parent_id")), 5, "rrf_score");

        // p1 gets hits from c1(rank2, w=1.2) + c2(rank3, w=1.2) + c1(rank1, w=1.0),
        // beating p2 (rank1 w=1.2 + rank2 w=1.0).
        assertThat(fused).extracting(doc -> doc.getMetadata().get("parent_id")).containsExactly("p1", "p2");
    }

    @Test
    void deduplicatesRepeatedSameDocumentWithinSingleRankingAndValidatesInputs() {
        var docA = Document.builder().id("a").text("alpha").build();
        var docB = Document.builder().id("b").text("beta").build();

        List<Document> fused = RrfDocumentJoiner.fuse(
                List.of(new RrfDocumentJoiner.WeightedRanking("bm25", 1.0, List.of(docA, docA, docB))), 60,
                Document::getId, 5, null);

        assertThat(fused).extracting(Document::getId).containsExactly("a", "b");
        assertThat(fused.get(0).getScore()).isCloseTo(1.0 / 61, org.assertj.core.data.Offset.offset(1e-9));
        assertThat(fused.get(1).getScore()).isCloseTo(1.0 / 62, org.assertj.core.data.Offset.offset(1e-9));

        assertThatIllegalArgumentException().isThrownBy(() -> RrfDocumentJoiner.builder().k(0));
        assertThatIllegalArgumentException().isThrownBy(() -> RrfDocumentJoiner.builder().maxDocuments(0));
        assertThatIllegalArgumentException()
            .isThrownBy(() -> new RrfDocumentJoiner.WeightedRanking("bm25", 0.0, List.of()));
    }

}
