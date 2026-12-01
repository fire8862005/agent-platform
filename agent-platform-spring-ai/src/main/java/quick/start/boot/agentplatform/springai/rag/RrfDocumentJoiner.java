package quick.start.boot.agentplatform.springai.rag;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.Query;
import org.springframework.ai.rag.retrieval.join.DocumentJoiner;

/**
 * 基于 Reciprocal Rank Fusion (RRF) 的文档融合器，实现 Spring AI 原生 {@link DocumentJoiner}。
 * <p>
 * 仅依据各路召回的排名位置融合（{@code weight / (k + rank)}），避免不同检索器分数量纲不可比的问题； 同时支持自定义去重键（例如按父块 ID
 * 聚合多子块命中并累计权重）。
 */
public final class RrfDocumentJoiner implements DocumentJoiner {

    public static final int DEFAULT_K = 60;

    public static final String DEFAULT_SCORE_METADATA_KEY = "rrf_score";

    private final int k;

    private final Function<Document, String> dedupKey;

    private final int maxDocuments;

    private final String scoreMetadataKey;

    private RrfDocumentJoiner(Builder builder) {
        this.k = builder.k;
        this.dedupKey = builder.dedupKey;
        this.maxDocuments = builder.maxDocuments;
        this.scoreMetadataKey = builder.scoreMetadataKey;
    }

    public static Builder builder() {
        return new Builder();
    }

    @Override
    public List<Document> join(Map<Query, List<List<Document>>> documentsForQuery) {
        Objects.requireNonNull(documentsForQuery, "documentsForQuery");
        var rankings = new ArrayList<WeightedRanking>();
        int index = 0;
        for (var lists : documentsForQuery.values()) {
            if (lists == null) {
                continue;
            }
            for (var list : lists) {
                if (list != null && !list.isEmpty()) {
                    rankings.add(new WeightedRanking("list-" + index++, 1.0, list));
                }
            }
        }
        return fuse(rankings, k, dedupKey, maxDocuments, scoreMetadataKey);
    }

    /** 对多路带权重排名列表执行确定性 RRF 融合并按融合分降序返回。 */
    public static List<Document> fuse(List<WeightedRanking> rankings, int k, Function<Document, String> dedupKey,
            int maxDocuments, String scoreMetadataKey) {
        Objects.requireNonNull(rankings, "rankings");
        Objects.requireNonNull(dedupKey, "dedupKey");
        validatePositive(k, "k");
        validatePositive(maxDocuments, "maxDocuments");
        var entries = new LinkedHashMap<String, Candidate>();
        int order = 0;
        for (var ranking : rankings) {
            if (ranking == null || ranking.documents().isEmpty()) {
                continue;
            }
            order = accumulate(ranking, k, dedupKey, entries, order);
        }
        return entries.values()
            .stream()
            .sorted(Comparator.comparingDouble(Candidate::score).reversed().thenComparingInt(Candidate::order))
            .limit(maxDocuments)
            .map(candidate -> scoredCopy(candidate, scoreMetadataKey))
            .toList();
    }

    private static int accumulate(WeightedRanking ranking, int k, Function<Document, String> dedupKey,
            Map<String, Candidate> entries, int nextOrder) {
        var seenDocIds = new HashSet<String>();
        int rank = 0;
        int order = nextOrder;
        for (Document document : ranking.documents()) {
            if (document == null) {
                continue;
            }
            String docId = document.getId();
            if (docId != null && !seenDocIds.add(docId)) {
                continue;
            }
            rank++;
            String key = resolveKey(document, dedupKey);
            double contribution = ranking.weight() / (k + rank);
            Candidate existing = entries.get(key);
            if (existing == null) {
                entries.put(key, new Candidate(document, contribution, order++));
            }
            else {
                existing.addScore(contribution);
            }
        }
        return order;
    }

    private static String resolveKey(Document document, Function<Document, String> dedupKey) {
        String key = dedupKey.apply(document);
        if (key != null && !key.isBlank()) {
            return key;
        }
        String id = document.getId();
        if (id != null && !id.isBlank()) {
            return id;
        }
        return Integer.toHexString(System.identityHashCode(document));
    }

    private static Document scoredCopy(Candidate candidate, String scoreMetadataKey) {
        var builder = candidate.document.mutate().score(candidate.score);
        if (scoreMetadataKey != null && !scoreMetadataKey.isBlank()) {
            builder.metadata(scoreMetadataKey, candidate.score);
        }
        return builder.build();
    }

    private static void validatePositive(int value, String name) {
        if (value < 1) {
            throw new IllegalArgumentException(name + " must be positive");
        }
    }

    public record WeightedRanking(String name, double weight, List<Document> documents) {

        public WeightedRanking {
            if (name == null || name.isBlank()) {
                throw new IllegalArgumentException("ranking name must not be blank");
            }
            if (!Double.isFinite(weight) || weight <= 0.0) {
                throw new IllegalArgumentException("ranking weight must be positive and finite");
            }
            documents = List.copyOf(Objects.requireNonNull(documents, "documents"));
        }

    }

    private static final class Candidate {

        private final Document document;

        private double score;

        private final int order;

        private Candidate(Document document, double score, int order) {
            this.document = document;
            this.score = score;
            this.order = order;
        }

        private void addScore(double delta) {
            this.score += delta;
        }

        private double score() {
            return score;
        }

        private int order() {
            return order;
        }

    }

    public static final class Builder {

        private int k = DEFAULT_K;

        private Function<Document, String> dedupKey = Document::getId;

        private int maxDocuments = Integer.MAX_VALUE;

        private String scoreMetadataKey = DEFAULT_SCORE_METADATA_KEY;

        private Builder() {
        }

        public Builder k(int k) {
            validatePositive(k, "k");
            this.k = k;
            return this;
        }

        public Builder dedupKey(Function<Document, String> dedupKey) {
            this.dedupKey = Objects.requireNonNull(dedupKey, "dedupKey");
            return this;
        }

        public Builder maxDocuments(int maxDocuments) {
            validatePositive(maxDocuments, "maxDocuments");
            this.maxDocuments = maxDocuments;
            return this;
        }

        public Builder scoreMetadataKey(String scoreMetadataKey) {
            this.scoreMetadataKey = scoreMetadataKey;
            return this;
        }

        public RrfDocumentJoiner build() {
            return new RrfDocumentJoiner(this);
        }

    }

}
