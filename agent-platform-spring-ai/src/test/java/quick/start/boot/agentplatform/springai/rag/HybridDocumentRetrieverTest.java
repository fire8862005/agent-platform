package quick.start.boot.agentplatform.springai.rag;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.Query;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

class HybridDocumentRetrieverTest {

    @Test
    void runsBranchesConcurrentlyAndAppliesWeightedRrfFusion() {
        var entered = new CountDownLatch(2);
        var bm25Only = Document.builder().id("sku-1023").text("SKU A-1023").build();
        var shared = Document.builder().id("policy-1").text("East China Q3 rebate").build();
        var vectorOnly = Document.builder().id("general-1").text("General rebate guide").build();

        var retriever = HybridDocumentRetriever.builder().branch("bm25", query -> {
            entered.countDown();
            await(entered);
            return List.of(bm25Only, shared);
        }, 1.2).branch("vector", query -> {
            entered.countDown();
            await(entered);
            return List.of(vectorOnly, shared);
        }, 1.0).branchTimeout(Duration.ofSeconds(2)).maxDocuments(3).build();

        List<Document> result = retriever.retrieve(new Query("华东区 Q3 返利 A-1023"));

        assertThat(result).extracting(Document::getId).containsExactly("policy-1", "sku-1023", "general-1");
    }

    @Test
    void degradesGracefullyWhenOneBranchTimesOutOrThrows() {
        var doc = Document.builder().id("fast-doc").text("fast result").build();

        var retriever = HybridDocumentRetriever.builder().branch("slow", query -> {
            try {
                Thread.sleep(2000);
            }
            catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            return List.of(Document.builder().id("late").text("late").build());
        }).branch("broken", query -> {
            throw new RuntimeException("ES unavailable");
        }).branch("fast", query -> List.of(doc)).branchTimeout(Duration.ofMillis(120)).build();

        List<Document> result = retriever.retrieve(new Query("question"));

        assertThat(result).extracting(Document::getId).containsExactly("fast-doc");
    }

    @Test
    void failsClosedWhenAllBranchesFailUnlessExplicitlyAllowed() {
        var strict = HybridDocumentRetriever.builder().branch("a", query -> {
            throw new RuntimeException("down");
        }).build();
        assertThatIllegalStateException().isThrownBy(() -> strict.retrieve(new Query("q")))
            .withMessageContaining("all hybrid retrieval branches failed");

        var lenient = HybridDocumentRetriever.builder().branch("a", query -> {
            throw new RuntimeException("down");
        }).requireAtLeastOneSuccess(false).build();
        assertThat(lenient.retrieve(new Query("q"))).isEmpty();

        assertThatIllegalArgumentException().isThrownBy(() -> HybridDocumentRetriever.builder().build());
        assertThatIllegalArgumentException().isThrownBy(
                () -> HybridDocumentRetriever.builder().branch("a", q -> List.of()).branch("a", q -> List.of()));
    }

    @Test
    void degradesRejectedBranchSubmissionsAndFailsClosedWhenAllRejected() {
        var doc = Document.builder().id("b1-doc").text("ok").build();
        var submitted = new AtomicInteger(0);
        Executor oneSlot = task -> {
            if (submitted.incrementAndGet() == 1) {
                Thread.ofVirtual().start(task);
            }
            else {
                throw new RejectedExecutionException("pool saturated");
            }
        };

        var partial = HybridDocumentRetriever.builder()
            .executor(oneSlot)
            .branchTimeout(Duration.ofSeconds(1))
            .branch("b1", query -> List.of(doc))
            .branch("b2", query -> List.of(Document.builder().id("b2-doc").text("never").build()))
            .build();
        assertThat(partial.retrieve(new Query("q"))).extracting(Document::getId).containsExactly("b1-doc");

        Executor rejectAll = task -> {
            throw new RejectedExecutionException("pool saturated");
        };
        var strictAllRejected = HybridDocumentRetriever.builder()
            .executor(rejectAll)
            .branch("b1", query -> List.of(doc))
            .build();
        assertThatIllegalStateException().isThrownBy(() -> strictAllRejected.retrieve(new Query("q")))
            .withMessageContaining("all hybrid retrieval branches failed")
            .withCauseInstanceOf(RejectedExecutionException.class);

        var lenientAllRejected = HybridDocumentRetriever.builder()
            .executor(rejectAll)
            .branch("b1", query -> List.of(doc))
            .requireAtLeastOneSuccess(false)
            .build();
        assertThat(lenientAllRejected.retrieve(new Query("q"))).isEmpty();
    }

    @Test
    void cancelsRunningBranchesWhenCallerThreadIsInterrupted() throws Exception {
        var branchStarted = new CountDownLatch(1);
        var branchInterrupted = new CountDownLatch(1);
        var retriever = HybridDocumentRetriever.builder().branchTimeout(Duration.ofSeconds(5)).branch("slow", query -> {
            branchStarted.countDown();
            try {
                Thread.sleep(5_000);
            }
            catch (InterruptedException ex) {
                branchInterrupted.countDown();
                Thread.currentThread().interrupt();
            }
            return List.of();
        }).build();

        var callerFailed = new CountDownLatch(1);
        var caller = Thread.ofPlatform().start(() -> {
            try {
                retriever.retrieve(new Query("q"));
            }
            catch (IllegalStateException ex) {
                if (Thread.currentThread().isInterrupted()) {
                    callerFailed.countDown();
                }
            }
        });

        assertThat(branchStarted.await(1, TimeUnit.SECONDS)).isTrue();
        caller.interrupt();
        assertThat(callerFailed.await(1, TimeUnit.SECONDS)).isTrue();
        assertThat(branchInterrupted.await(1, TimeUnit.SECONDS)).isTrue();
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(1, TimeUnit.SECONDS)) {
                throw new AssertionError("branches did not execute concurrently");
            }
        }
        catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new AssertionError(error);
        }
    }

}
