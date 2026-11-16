package quick.start.boot.agentplatform.springai;

import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.Query;
import org.springframework.ai.rag.generation.augmentation.QueryAugmenter;
import quick.start.boot.agentplatform.core.RetrievalSource;

/** 在 Agent Runtime 中将成功送入 Spring AI 查询增强器的文档来源写入本次证据轨迹。 */
public final class RetrievalEvidenceQueryAugmenter implements QueryAugmenter {

    private static final Logger log = LoggerFactory.getLogger(RetrievalEvidenceQueryAugmenter.class);

    private final QueryAugmenter delegate;

    private final Function<Document, RetrievalSource> sourceMapper;

    public RetrievalEvidenceQueryAugmenter(QueryAugmenter delegate, Function<Document, RetrievalSource> sourceMapper) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.sourceMapper = Objects.requireNonNull(sourceMapper, "sourceMapper");
    }

    @Override
    public Query augment(Query query, List<Document> documents) {
        Query augmented = Objects.requireNonNull(delegate.augment(query, documents), "query augmenter returned null");
        var execution = AgentRequestContext.fromContext(query.context());
        List<RetrievalSource> sources = Objects.requireNonNull(documents, "documents")
            .stream()
            .map(document -> Objects.requireNonNull(sourceMapper.apply(document), "source mapper returned null"))
            .toList();
        sources.forEach(execution::record);
        log.debug("agent.rag.evidence.recorded executionId={} documentCount={} sourceCount={}", execution.executionId(),
                documents.size(), sources.size());
        return augmented;
    }

}
