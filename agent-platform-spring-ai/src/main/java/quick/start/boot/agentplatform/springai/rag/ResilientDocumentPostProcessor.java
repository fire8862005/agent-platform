package quick.start.boot.agentplatform.springai.rag;

import java.time.Duration;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.Query;
import org.springframework.ai.rag.postretrieval.document.DocumentPostProcessor;

/**
 * 带硬超时降级、低置信度分数门槛过滤与 TopN 截断的文档后处理器，实现 Spring AI 原生 {@link DocumentPostProcessor}。
 * <p>
 * 典型用法是包裹业务侧重排器（如 Cross-Encoder Rerank）或上下文压缩器：重排超时或异常时自动降级回原始检索顺序， 避免拖慢整条 RAG 链路；同时通过
 * {@code minScore} 过滤低相关性噪音（必要时返回空列表触发下游拒答）， 并始终在出口强制执行 {@code maxDocuments} 截断以保护上下文预算。
 * <p>
 * 为隔离超时后仍在后台运行的 {@code delegate} 对降级结果的延迟写入，传入 {@code delegate} 的文档列表会复制 {@link Document}
 * 及其中标准可变容器（{@code Map}/{@code List}/{@code Set}）；自定义可变元数据对象需由调用方保证不可变性。
 */
public final class ResilientDocumentPostProcessor implements DocumentPostProcessor {

    private static final Logger log = LoggerFactory.getLogger(ResilientDocumentPostProcessor.class);

    public static final Duration DEFAULT_TIMEOUT = Duration.ofMillis(300);

    private final String name;

    private final DocumentPostProcessor delegate;

    private final Duration timeout;

    private final Executor executor;

    private final Double minScore;

    private final Function<Document, Double> scoreExtractor;

    private final boolean applyMinScoreOnFallback;

    private final int maxDocuments;

    private ResilientDocumentPostProcessor(Builder builder) {
        this.name = builder.name;
        this.delegate = builder.delegate;
        this.timeout = builder.timeout;
        this.executor = builder.executor;
        this.minScore = builder.minScore;
        this.scoreExtractor = builder.scoreExtractor;
        this.applyMinScoreOnFallback = builder.applyMinScoreOnFallback;
        this.maxDocuments = builder.maxDocuments;
    }

    public static Builder builder() {
        return new Builder();
    }

    @Override
    public List<Document> process(Query query, List<Document> documents) {
        Objects.requireNonNull(query, "query");
        Objects.requireNonNull(documents, "documents");
        if (documents.isEmpty()) {
            return List.of();
        }
        String executionId = RagDiagnostics.executionId(query);
        long startNanos = System.nanoTime();
        List<Document> inputCopy = List.copyOf(documents);
        DelegateResult delegateResult = runDelegate(query, inputCopy, executionId);
        List<Document> candidates = delegateResult.documents();
        if (shouldFilterByScore(delegateResult.degraded())) {
            candidates = filterByMinScore(candidates);
        }
        List<Document> result = capDocuments(candidates);
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
        log.debug(
                "agent.rag.postprocess.completed executionId={} name={} inputCount={} outputCount={} degraded={} durationMs={}",
                executionId, RagDiagnostics.label(name), inputCopy.size(), result.size(), delegateResult.degraded(),
                elapsedMs);
        return result;
    }

    private DelegateResult runDelegate(Query query, List<Document> documents, String executionId) {
        if (delegate == null) {
            return new DelegateResult(documents, false);
        }
        List<Document> isolatedInput = copyDocuments(documents);
        RagDiagnostics.TimedOutcome<List<Document>> outcome = RagDiagnostics.executeWithTimeout(
                () -> delegate.process(query, isolatedInput), timeout, executor,
                "document post-processing interrupted");
        if (outcome.status() == RagDiagnostics.OutcomeStatus.SUCCEEDED && outcome.value() != null) {
            return new DelegateResult(outcome.value(), false);
        }
        RagDiagnostics.logDegradation(log, "agent.rag.postprocess.degraded", executionId, name, outcome, timeout,
                "null_result");
        return new DelegateResult(documents, true);
    }

    private static List<Document> copyDocuments(List<Document> documents) {
        var copies = new ArrayList<Document>(documents.size());
        for (Document document : documents) {
            copies.add(document == null ? null : copyDocument(document));
        }
        return copies;
    }

    private static Document copyDocument(Document source) {
        var seen = new IdentityHashMap<Object, Object>();
        Document.Builder builder = Document.builder().id(source.getId()).score(source.getScore());
        if (source.isText()) {
            builder.text(source.getText());
        }
        else if (source.getMedia() != null) {
            builder.media(source.getMedia());
        }
        builder.metadata(copyMap(source.getMetadata(), seen));
        Document copy = builder.build();
        copy.setContentFormatter(source.getContentFormatter());
        return copy;
    }

    private static Map<String, Object> copyMap(Map<String, Object> source, IdentityHashMap<Object, Object> seen) {
        var copy = new LinkedHashMap<String, Object>(source.size());
        seen.put(source, copy);
        for (Map.Entry<String, Object> entry : source.entrySet()) {
            copy.put(entry.getKey(), copyValue(entry.getValue(), seen));
        }
        return copy;
    }

    private static Object copyValue(Object value, IdentityHashMap<Object, Object> seen) {
        if (value == null) {
            return null;
        }
        Object existing = seen.get(value);
        if (existing != null) {
            return existing;
        }
        if (value instanceof Map<?, ?> map) {
            return copyGenericMap(map, seen);
        }
        if (value instanceof List<?> list) {
            return copyList(list, seen);
        }
        if (value instanceof Set<?> set) {
            return copySet(set, seen);
        }
        return value;
    }

    private static Map<Object, Object> copyGenericMap(Map<?, ?> source, IdentityHashMap<Object, Object> seen) {
        var copy = new LinkedHashMap<Object, Object>(source.size());
        seen.put(source, copy);
        for (Map.Entry<?, ?> entry : source.entrySet()) {
            copy.put(copyValue(entry.getKey(), seen), copyValue(entry.getValue(), seen));
        }
        return copy;
    }

    private static List<Object> copyList(List<?> source, IdentityHashMap<Object, Object> seen) {
        var copy = new ArrayList<Object>(source.size());
        seen.put(source, copy);
        for (Object item : source) {
            copy.add(copyValue(item, seen));
        }
        return copy;
    }

    private static Set<Object> copySet(Set<?> source, IdentityHashMap<Object, Object> seen) {
        var copy = new LinkedHashSet<Object>(source.size());
        seen.put(source, copy);
        for (Object item : source) {
            copy.add(copyValue(item, seen));
        }
        return copy;
    }

    private boolean shouldFilterByScore(boolean degraded) {
        return minScore != null && (!degraded || applyMinScoreOnFallback);
    }

    private List<Document> filterByMinScore(List<Document> documents) {
        var kept = new ArrayList<Document>(documents.size());
        for (Document document : documents) {
            if (document == null) {
                continue;
            }
            Double score = scoreExtractor.apply(document);
            if (score != null && Double.isFinite(score) && score >= minScore) {
                kept.add(document);
            }
        }
        return kept;
    }

    private List<Document> capDocuments(List<Document> documents) {
        var result = new ArrayList<Document>(Math.min(documents.size(), maxDocuments));
        for (Document document : documents) {
            if (document == null) {
                continue;
            }
            result.add(document);
            if (result.size() >= maxDocuments) {
                break;
            }
        }
        return List.copyOf(result);
    }

    private record DelegateResult(List<Document> documents, boolean degraded) {
    }

    public static final class Builder {

        private String name = "post-processor";

        private DocumentPostProcessor delegate;

        private Duration timeout = DEFAULT_TIMEOUT;

        private Executor executor = RagDiagnostics.defaultExecutor();

        private Double minScore;

        private Function<Document, Double> scoreExtractor = Document::getScore;

        private boolean applyMinScoreOnFallback;

        private int maxDocuments = Integer.MAX_VALUE;

        private Builder() {
        }

        public Builder name(String name) {
            this.name = RagDiagnostics.requireNonBlank(name, "name");
            return this;
        }

        public Builder delegate(DocumentPostProcessor delegate) {
            this.delegate = delegate;
            return this;
        }

        public Builder timeout(Duration timeout) {
            this.timeout = RagDiagnostics.requirePositive(timeout, "timeout");
            return this;
        }

        public Builder executor(Executor executor) {
            this.executor = Objects.requireNonNull(executor, "executor");
            return this;
        }

        public Builder minScore(double minScore) {
            if (!Double.isFinite(minScore)) {
                throw new IllegalArgumentException("minScore must be finite");
            }
            this.minScore = minScore;
            return this;
        }

        public Builder scoreExtractor(Function<Document, Double> scoreExtractor) {
            this.scoreExtractor = Objects.requireNonNull(scoreExtractor, "scoreExtractor");
            return this;
        }

        /**
         * 当 {@code delegate} 降级回退到原始检索列表时，是否仍执行 {@code minScore} 过滤。 默认
         * {@code false}，避免重排分数阈值误杀量纲不同的粗排/RRF 分数。
         */
        public Builder applyMinScoreOnFallback(boolean applyMinScoreOnFallback) {
            this.applyMinScoreOnFallback = applyMinScoreOnFallback;
            return this;
        }

        public Builder maxDocuments(int maxDocuments) {
            this.maxDocuments = RagDiagnostics.requirePositive(maxDocuments, "maxDocuments");
            return this;
        }

        public ResilientDocumentPostProcessor build() {
            return new ResilientDocumentPostProcessor(this);
        }

    }

}
