package quick.start.boot.agentplatform.sample.context;

import java.util.List;
import java.util.ArrayList;
import java.util.Map;
import java.util.UUID;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import org.springframework.ai.vectorstore.SimpleVectorStore;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;

/** 一次构建后只读的小型知识库快照。 */
public final class KnowledgeIndex {

    private static final String TENANT = "tenant";

    private static final String VERSION = "version";

    public static final String SOURCE = "source";

    private static final int TOP_K = 3;

    private static final double MIN_SIMILARITY = 0.55;

    private static final int CHUNK_TOKENS = 128;

    private final SimpleVectorStore store;

    public KnowledgeIndex(EmbeddingModel embeddings, List<Source> sources) {
        var keys = new java.util.HashSet<String>();
        for (var source : sources) {
            if (!keys.add(sourceKey(source)))
                throw new IllegalArgumentException("duplicate knowledge source version");
        }
        store = SimpleVectorStore.builder(embeddings).build();
        var splitter = TokenTextSplitter.builder()
            .withChunkSize(CHUNK_TOKENS)
            .withMinChunkSizeChars(20)
            .withMinChunkLengthToEmbed(1)
            .build();
        var documents = new ArrayList<Document>();
        for (var source : sources) {
            var chunks = splitter.apply(List.of(new Document(source.text())));
            for (int index = 0; index < chunks.size(); index++) {
                String seed = sourceKey(source) + "." + index;
                String id = UUID.nameUUIDFromBytes(seed.getBytes(StandardCharsets.UTF_8)).toString();
                documents.add(new Document(id, chunks.get(index).getText(), Map.of(TENANT, source.scope().tenant(),
                        VERSION, source.scope().version(), SOURCE, source.sourceId())));
            }
        }
        store.add(documents);
    }

    public List<Document> retrieve(String question, Scope scope) {
        if (question == null || question.isBlank())
            throw new IllegalArgumentException("question is blank");
        var filter = new FilterExpressionBuilder();
        var expression = filter.and(filter.eq(TENANT, scope.tenant()), filter.eq(VERSION, scope.version())).build();
        return List.copyOf(store.similaritySearch(SearchRequest.builder()
            .query(question)
            .topK(TOP_K)
            .similarityThreshold(MIN_SIMILARITY)
            .filterExpression(expression)
            .build()));
    }

    private static String encode(String text) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    private static String sourceKey(Source source) {
        return encode(source.scope().tenant()) + "." + encode(source.scope().version()) + "."
                + encode(source.sourceId());
    }

    public record Scope(String tenant, String version) {
        public Scope {
            requireText(tenant);
            requireText(version);
        }
    }

    public record Source(Scope scope, String sourceId, String text) {
        public Source {
            java.util.Objects.requireNonNull(scope, "scope");
            requireText(sourceId);
            requireText(text);
        }
    }

    private static void requireText(String text) {
        if (text == null || text.isBlank())
            throw new IllegalArgumentException("knowledge field is blank");
    }

}
