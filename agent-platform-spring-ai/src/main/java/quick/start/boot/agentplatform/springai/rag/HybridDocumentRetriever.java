package quick.start.boot.agentplatform.springai.rag;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.Query;
import org.springframework.ai.rag.retrieval.search.DocumentRetriever;

/**
 * 多路并发混合检索器（例如 BM25/全文 + 向量），实现 Spring AI 原生 {@link DocumentRetriever}。
 * <p>
 * 各路检索在独立任务中并发执行并受单路硬超时保护；单路超时或异常自动降级， 成功返回的各路结果经 {@link RrfDocumentJoiner} 按权重做 RRF
 * 融合并去重。
 */
public final class HybridDocumentRetriever implements DocumentRetriever {

    private static final Logger log = LoggerFactory.getLogger(HybridDocumentRetriever.class);

    private final List<Branch> branches;

    private final Duration branchTimeout;

    private final Executor executor;

    private final int rrfK;

    private final Function<Document, String> dedupKey;

    private final int maxDocuments;

    private final String scoreMetadataKey;

    private final boolean requireAtLeastOneSuccess;

    private HybridDocumentRetriever(Builder builder) {
        this.branches = List.copyOf(builder.branches.values());
        this.branchTimeout = builder.branchTimeout;
        this.executor = builder.executor;
        this.rrfK = builder.rrfK;
        this.dedupKey = builder.dedupKey;
        this.maxDocuments = builder.maxDocuments;
        this.scoreMetadataKey = builder.scoreMetadataKey;
        this.requireAtLeastOneSuccess = builder.requireAtLeastOneSuccess;
    }

    public static Builder builder() {
        return new Builder();
    }

    @Override
    public List<Document> retrieve(Query query) {
        Objects.requireNonNull(query, "query");
        String executionId = RagDiagnostics.executionId(query);
        long startNanos = System.nanoTime();
        var pending = launchBranches(query);
        var outcome = collectBranches(pending, executionId);
        if (outcome.succeeded() == 0 && requireAtLeastOneSuccess) {
            throw new IllegalStateException("all hybrid retrieval branches failed", outcome.firstError());
        }
        List<Document> fused = RrfDocumentJoiner.fuse(outcome.rankings(), rrfK, dedupKey, maxDocuments,
                scoreMetadataKey);
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
        log.debug(
                "agent.rag.hybrid.completed executionId={} branches={} succeeded={} degraded={} resultCount={} durationMs={}",
                executionId, branches.size(), outcome.succeeded(), branches.size() - outcome.succeeded(), fused.size(),
                elapsedMs);
        return fused;
    }

    private List<PendingBranch> launchBranches(Query query) {
        var pending = new ArrayList<PendingBranch>(branches.size());
        for (Branch branch : branches) {
            FutureTask<List<Document>> future = new FutureTask<>(() -> {
                List<Document> docs = branch.retriever().retrieve(query);
                return docs == null ? List.of() : docs;
            });
            try {
                executor.execute(future);
                pending.add(new PendingBranch(branch, future, null));
            }
            catch (Exception error) {
                pending.add(new PendingBranch(branch, null, error));
            }
            catch (Throwable fatal) {
                cancelRemaining(pending);
                throw fatal;
            }
        }
        return pending;
    }

    private BranchCollection collectBranches(List<PendingBranch> pending, String executionId) {
        var rankings = new ArrayList<RrfDocumentJoiner.WeightedRanking>(pending.size());
        long deadlineNanos = System.nanoTime() + branchTimeout.toNanos();
        int succeeded = 0;
        Throwable firstError = null;
        for (PendingBranch item : pending) {
            if (item.submissionError() != null) {
                firstError = firstError == null ? item.submissionError() : firstError;
                log.warn("agent.rag.hybrid.degraded executionId={} branch={} reason=error errorType={}", executionId,
                        RagDiagnostics.label(item.branch().name()), RagDiagnostics.errorType(item.submissionError()));
                continue;
            }
            long remainingNanos = Math.max(1L, deadlineNanos - System.nanoTime());
            try {
                List<Document> docs = item.future().get(remainingNanos, TimeUnit.NANOSECONDS);
                succeeded++;
                rankings.add(new RrfDocumentJoiner.WeightedRanking(item.branch().name(), item.branch().weight(), docs));
            }
            catch (TimeoutException timeout) {
                item.future().cancel(true);
                firstError = firstError == null ? timeout : firstError;
                log.warn("agent.rag.hybrid.degraded executionId={} branch={} reason=timeout", executionId,
                        RagDiagnostics.label(item.branch().name()));
            }
            catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                cancelRemaining(pending);
                throw new IllegalStateException("hybrid retrieval interrupted", interrupted);
            }
            catch (Exception error) {
                firstError = firstError == null ? error : firstError;
                log.warn("agent.rag.hybrid.degraded executionId={} branch={} reason=error errorType={}", executionId,
                        RagDiagnostics.label(item.branch().name()), RagDiagnostics.errorType(error));
            }
        }
        return new BranchCollection(rankings, succeeded, firstError);
    }

    private static void cancelRemaining(List<PendingBranch> pending) {
        for (PendingBranch item : pending) {
            if (item.future() != null) {
                item.future().cancel(true);
            }
        }
    }

    private record Branch(String name, DocumentRetriever retriever, double weight) {
    }

    private record PendingBranch(Branch branch, FutureTask<List<Document>> future, Exception submissionError) {
    }

    private record BranchCollection(List<RrfDocumentJoiner.WeightedRanking> rankings, int succeeded,
            Throwable firstError) {
    }

    public static final class Builder {

        private final LinkedHashMap<String, Branch> branches = new LinkedHashMap<>();

        private Duration branchTimeout = Duration.ofSeconds(3);

        private Executor executor = RagDiagnostics.defaultExecutor();

        private int rrfK = RrfDocumentJoiner.DEFAULT_K;

        private Function<Document, String> dedupKey = Document::getId;

        private int maxDocuments = Integer.MAX_VALUE;

        private String scoreMetadataKey = RrfDocumentJoiner.DEFAULT_SCORE_METADATA_KEY;

        private boolean requireAtLeastOneSuccess = true;

        private Builder() {
        }

        public Builder branch(String name, DocumentRetriever retriever) {
            return branch(name, retriever, 1.0);
        }

        public Builder branch(String name, DocumentRetriever retriever, double weight) {
            if (name == null || name.isBlank()) {
                throw new IllegalArgumentException("branch name must not be blank");
            }
            Objects.requireNonNull(retriever, "retriever");
            if (!Double.isFinite(weight) || weight <= 0.0) {
                throw new IllegalArgumentException("branch weight must be positive and finite");
            }
            if (branches.containsKey(name)) {
                throw new IllegalArgumentException("duplicate retrieval branch: " + name);
            }
            branches.put(name, new Branch(name, retriever, weight));
            return this;
        }

        public Builder branchTimeout(Duration branchTimeout) {
            this.branchTimeout = RagDiagnostics.requirePositive(branchTimeout, "branchTimeout");
            return this;
        }

        public Builder executor(Executor executor) {
            this.executor = Objects.requireNonNull(executor, "executor");
            return this;
        }

        public Builder rrfK(int rrfK) {
            this.rrfK = RagDiagnostics.requirePositive(rrfK, "rrfK");
            return this;
        }

        public Builder dedupKey(Function<Document, String> dedupKey) {
            this.dedupKey = Objects.requireNonNull(dedupKey, "dedupKey");
            return this;
        }

        public Builder maxDocuments(int maxDocuments) {
            this.maxDocuments = RagDiagnostics.requirePositive(maxDocuments, "maxDocuments");
            return this;
        }

        public Builder scoreMetadataKey(String scoreMetadataKey) {
            this.scoreMetadataKey = scoreMetadataKey;
            return this;
        }

        public Builder requireAtLeastOneSuccess(boolean requireAtLeastOneSuccess) {
            this.requireAtLeastOneSuccess = requireAtLeastOneSuccess;
            return this;
        }

        public HybridDocumentRetriever build() {
            if (branches.isEmpty()) {
                throw new IllegalArgumentException("at least one retrieval branch is required");
            }
            return new HybridDocumentRetriever(this);
        }

    }

}
