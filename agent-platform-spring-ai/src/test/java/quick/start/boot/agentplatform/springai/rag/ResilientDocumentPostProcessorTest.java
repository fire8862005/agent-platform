package quick.start.boot.agentplatform.springai.rag;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.Query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ResilientDocumentPostProcessorTest {

    @Test
    void reranksFiltersByMinScoreAndCapsTopNOnSuccess() {
        var d1 = Document.builder().id("d1").text("low").score(0.2).build();
        var d2 = Document.builder().id("d2").text("high-1").score(0.9).build();
        var d3 = Document.builder().id("d3").text("high-2").score(0.8).build();
        var d4 = Document.builder().id("d4").text("no-score").build();

        var processor = ResilientDocumentPostProcessor.builder()
            .name("cross-encoder")
            .delegate((q, docs) -> List.of(d2, d3, d1, d4))
            .minScore(0.75)
            .maxDocuments(1)
            .build();

        List<Document> result = processor.process(new Query("报销标准"), List.of(d1, d2, d3, d4));

        assertThat(result).extracting(Document::getId).containsExactly("d2");
    }

    @Test
    void fallsBackToInputAndStillEnforcesMaxDocumentsOnTimeout() throws Exception {
        var interrupted = new CountDownLatch(1);
        var started = new CountDownLatch(1);
        var d1 = Document.builder().id("d1").text("a").score(0.015).build();
        var d2 = Document.builder().id("d2").text("b").score(0.012).build();
        var d3 = Document.builder().id("d3").text("c").score(0.010).build();

        var processor = ResilientDocumentPostProcessor.builder()
            .name("slow-rerank")
            .timeout(Duration.ofMillis(80))
            .minScore(0.7) // 重排量纲门槛；超时降级回 RRF 粗排时默认不应误杀
            .maxDocuments(2)
            .delegate((q, docs) -> {
                started.countDown();
                try {
                    Thread.sleep(5_000);
                }
                catch (InterruptedException ex) {
                    interrupted.countDown();
                    Thread.currentThread().interrupt();
                }
                return List.of();
            })
            .build();

        List<Document> result = processor.process(new Query("timeout"), List.of(d1, d2, d3));

        assertThat(started.await(1, TimeUnit.SECONDS)).isTrue();
        assertThat(result).extracting(Document::getId).containsExactly("d1", "d2");
        assertThat(interrupted.await(1, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void fallsBackOnExceptionAndRespectsApplyMinScoreOnFallback() {
        var d1 = Document.builder().id("d1").text("a").score(0.8).build();
        var d2 = Document.builder().id("d2").text("b").score(0.3).build();

        var processor = ResilientDocumentPostProcessor.builder().name("broken-rerank").delegate((q, docs) -> {
            throw new IllegalStateException("rerank down");
        }).minScore(0.5).applyMinScoreOnFallback(true).build();

        List<Document> result = processor.process(new Query("q"), List.of(d1, d2));

        assertThat(result).extracting(Document::getId).containsExactly("d1");
    }

    @Test
    void worksWithoutDelegateAsPureScoreGateReturningEmptyWhenAllBelowMinScore() {
        var low1 = Document.builder().id("d1").text("a").metadata(Map.of("rerankScore", 0.2)).build();
        var low2 = Document.builder().id("d2").text("b").metadata(Map.of("rerankScore", 0.35)).build();

        var gate = ResilientDocumentPostProcessor.builder()
            .minScore(0.6)
            .scoreExtractor(doc -> (Double) doc.getMetadata().get("rerankScore"))
            .maxDocuments(5)
            .build();

        assertThat(gate.process(new Query("无关问题"), List.of(low1, low2))).isEmpty();
        assertThat(gate.process(new Query("empty"), List.of())).isEmpty();
    }

    @Test
    void fallsBackAndStillCapsTopNWhenExecutorRejectsSubmission() {
        var d1 = Document.builder().id("d1").text("a").score(0.015).build();
        var d2 = Document.builder().id("d2").text("b").score(0.012).build();
        var processor = ResilientDocumentPostProcessor.builder().delegate((q, docs) -> docs).executor(task -> {
            throw new RejectedExecutionException("pool saturated");
        }).maxDocuments(1).build();

        assertThat(processor.process(new Query("q"), List.of(d1, d2))).extracting(Document::getId)
            .containsExactly("d1");
    }

    @Test
    void isolatesFallbackDocumentsFromLateDelegateMutationsAfterTimeout() throws Exception {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var finished = new CountDownLatch(1);
        var nestedList = new ArrayList<>(List.of("v1"));
        var nestedMap = new HashMap<String, Object>(Map.of("k", "initial"));
        var nestedSet = new HashSet<>(Set.of("s1"));
        var metadata = new HashMap<String, Object>();
        metadata.put("tags", nestedList);
        metadata.put("nested", nestedMap);
        metadata.put("labels", nestedSet);
        var original = Document.builder().id("doc").text("original").metadata(metadata).build();

        var processor = ResilientDocumentPostProcessor.builder()
            .timeout(Duration.ofMillis(80))
            .delegate((query, documents) -> {
                started.countDown();
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                boolean released = false;
                while (!released && System.nanoTime() < deadline) {
                    try {
                        released = release.await(50, TimeUnit.MILLISECONDS);
                    }
                    catch (InterruptedException ignored) {
                        // 模拟无法被中断停止的第三方重排逻辑
                    }
                }
                if (released) {
                    Document first = documents.getFirst();
                    first.getMetadata().put("lateWrite", true);
                    ((List<String>) first.getMetadata().get("tags")).add("lateTag");
                    ((Map<String, Object>) first.getMetadata().get("nested")).put("k", "mutated");
                    ((Set<String>) first.getMetadata().get("labels")).add("lateSet");
                }
                finished.countDown();
                return documents;
            })
            .build();

        List<Document> fallback = processor.process(new Query("q"), List.of(original));
        assertThat(fallback.getFirst().getMetadata()).doesNotContainKey("lateWrite");
        release.countDown();
        assertThat(finished.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(started.getCount()).isZero();
        assertThat(fallback.getFirst().getMetadata()).doesNotContainKey("lateWrite");
        assertThat(fallback.getFirst().getMetadata().get("tags")).isEqualTo(List.of("v1"));
        assertThat(fallback.getFirst().getMetadata().get("nested")).isEqualTo(Map.of("k", "initial"));
        assertThat(fallback.getFirst().getMetadata().get("labels")).isEqualTo(Set.of("s1"));
    }

    @Test
    void rejectsInvalidBuilderArguments() {
        assertThatThrownBy(() -> ResilientDocumentPostProcessor.builder().name(" "))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ResilientDocumentPostProcessor.builder().timeout(Duration.ZERO))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ResilientDocumentPostProcessor.builder().minScore(Double.NaN))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ResilientDocumentPostProcessor.builder().maxDocuments(0))
            .isInstanceOf(IllegalArgumentException.class);
    }

}
