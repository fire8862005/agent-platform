package quick.start.boot.agentplatform.springai.rag;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.Query;
import org.springframework.ai.rag.advisor.RetrievalAugmentationAdvisor;
import org.springframework.ai.rag.generation.augmentation.QueryAugmenter;
import org.springframework.ai.rag.postretrieval.document.DocumentPostProcessor;
import org.springframework.ai.rag.preretrieval.query.transformation.QueryTransformer;
import org.springframework.ai.rag.retrieval.search.DocumentRetriever;
import quick.start.boot.agentplatform.core.ExecutionMetadata;
import quick.start.boot.agentplatform.core.EvidenceRecord;
import quick.start.boot.agentplatform.core.RetrievalSource;
import quick.start.boot.agentplatform.springai.AgentClientFactory;
import quick.start.boot.agentplatform.springai.AgentRequestContext;
import reactor.core.scheduler.Schedulers;

/** 单路授权检索与编号引用组合入口；封装身份提取、单路直接调度与编号来源记录，保留 Spring AI 原生扩展接口。 */
public final class AgentRag {

    private AgentRag() {
    }

    /** 记录已返回的文档；未单独计时的检索以零表示，元数据只取应用显式指定的字段。 */
    public static RetrievalSource source(String knowledgeBase, String sourceId, Document doc,
            Map<String, Object> metadata) {
        return new RetrievalSource(knowledgeBase, sourceId, sourceId, doc.getId(), knowledgeBase, doc.getScore(),
                metadata, EvidenceRecord.Status.SUCCEEDED, java.time.Instant.now(), 0L);
    }

    /** 放在重排和过滤之后，最终没有可用文档时终止本轮，不调用问答模型。 */
    public static DocumentPostProcessor requireDocuments() {
        return (query, documents) -> {
            if (documents == null || documents.isEmpty())
                throw new NoDocuments();
            return documents;
        };
    }

    public static boolean isNoDocuments(Throwable failure) {
        return org.springframework.core.NestedExceptionUtils.getMostSpecificCause(failure) instanceof NoDocuments;
    }

    private static final class NoDocuments extends RuntimeException {

    }

    @FunctionalInterface
    public interface AuthorizedDocumentRetriever {

        List<Document> retrieve(ExecutionMetadata caller, String queryText);

    }

    /** 启用编号引用与来源记录；回答本身是否必须带合法引用由业务决定，可链式调用 {@link Cited#requireGrounded()}。 */
    public static Cited cited(AuthorizedDocumentRetriever retrieve, Function<Document, RetrievalSource> sourceMapper) {
        return new Cited(Objects.requireNonNull(retrieve, "retrieve"),
                Objects.requireNonNull(sourceMapper, "sourceMapper"), List.of(), List.of(), null, false);
    }

    /**
     * 启用编号引用、来源记录与构建期强制引用策略，等价于 {@code cited(retrieve, sourceMapper).requireGrounded()}。
     */
    public static Cited grounded(AuthorizedDocumentRetriever retrieve,
            Function<Document, RetrievalSource> sourceMapper) {
        return cited(retrieve, sourceMapper).requireGrounded();
    }

    /** 仅对接授权检索与现成 {@link QueryAugmenter}，保留原生 order=0，不附加编号或严格引用校验。 */
    public static Consumer<AgentClientFactory.Builder> augmented(AuthorizedDocumentRetriever retrieve,
            QueryAugmenter augmenter) {
        Objects.requireNonNull(retrieve, "retrieve");
        Objects.requireNonNull(augmenter, "augmenter");
        return builder -> {
            Objects.requireNonNull(builder, "builder");
            var advisor = RetrievalAugmentationAdvisor.builder()
                .documentRetriever(authorizedRetriever(retrieve))
                .queryAugmenter(augmenter)
                .taskExecutor(Runnable::run)
                .scheduler(Schedulers.immediate())
                .build();
            builder.advisors(advisor);
        };
    }

    private static DocumentRetriever authorizedRetriever(AuthorizedDocumentRetriever retrieve) {
        return query -> {
            ExecutionMetadata caller = AgentRequestContext.fromContext(query.context()).executionContext().metadata();
            List<Document> documents = retrieve.retrieve(caller, query.text());
            return documents == null ? List.of() : documents;
        };
    }

    private static QueryTransformer guardedTransformers(List<QueryTransformer> transformers) {
        return original -> {
            AgentRequestContext expected = AgentRequestContext.fromContext(original.context());
            String text = original.text();
            for (QueryTransformer transformer : transformers) {
                Query input = new QueryTransformerInput().snapshot(original, text, expected);
                Query transformed = Objects.requireNonNull(transformer.transform(input),
                        "queryTransformer returned null");
                if (input.context().get(AgentRequestContext.ADVISOR_CONTEXT_KEY) != expected) {
                    throw new IllegalStateException("query transformer must not modify reserved execution context");
                }
                Map<String, Object> outContext = transformed.context();
                if (outContext == null || outContext.get(AgentRequestContext.ADVISOR_CONTEXT_KEY) != expected) {
                    throw new IllegalStateException("query transformer must preserve execution context");
                }
                text = transformed.text();
            }
            // Spring AI 按 Query 分组检索结果，避免对整段历史和供应商元数据求哈希。
            return Query.builder()
                .text(text)
                .context(Map.of(AgentRequestContext.ADVISOR_CONTEXT_KEY, expected))
                .build();
        };
    }

    /** 不可变的编号检索配置；每次传入 {@code Builder.apply(...)} 均生成独立 Advisor 实例。 */
    public static final class Cited implements Consumer<AgentClientFactory.Builder> {

        private final AuthorizedDocumentRetriever retrieve;

        private final Function<Document, RetrievalSource> sourceMapper;

        private final List<QueryTransformer> queryTransformers;

        private final List<DocumentPostProcessor> postProcessors;

        private final CitedQueryAugmenter augmenterTemplate;

        private final boolean grounded;

        private Cited(AuthorizedDocumentRetriever retrieve, Function<Document, RetrievalSource> sourceMapper,
                List<QueryTransformer> queryTransformers, List<DocumentPostProcessor> postProcessors,
                CitedQueryAugmenter augmenterTemplate, boolean grounded) {
            this.retrieve = retrieve;
            this.sourceMapper = sourceMapper;
            this.queryTransformers = List.copyOf(queryTransformers);
            this.postProcessors = List.copyOf(postProcessors);
            this.augmenterTemplate = augmenterTemplate;
            this.grounded = grounded;
        }

        public Cited withQueryTransformers(List<QueryTransformer> transformers) {
            return new Cited(retrieve, sourceMapper, transformers, postProcessors, augmenterTemplate, grounded);
        }

        public Cited withPostProcessors(List<DocumentPostProcessor> processors) {
            return new Cited(retrieve, sourceMapper, queryTransformers, processors, augmenterTemplate, grounded);
        }

        public Cited withAugmenter(CitedQueryAugmenter template) {
            Objects.requireNonNull(template, "template");
            if (template.hasSourceMapper()) {
                throw new IllegalArgumentException("CitedQueryAugmenter template must not configure sourceMapper");
            }
            return new Cited(retrieve, sourceMapper, queryTransformers, postProcessors, template, grounded);
        }

        public Cited requireGrounded() {
            return grounded ? this
                    : new Cited(retrieve, sourceMapper, queryTransformers, postProcessors, augmenterTemplate, true);
        }

        @Override
        public void accept(AgentClientFactory.Builder builder) {
            Objects.requireNonNull(builder, "builder");
            if (grounded) {
                builder.evidencePolicy(CitationVerifier.groundedEvidencePolicy());
            }
            CitedQueryAugmenter augmenter = augmenterTemplate != null ? augmenterTemplate.withSourceMapper(sourceMapper)
                    : CitedQueryAugmenter.builder().sourceMapper(sourceMapper).build();
            var advisorBuilder = RetrievalAugmentationAdvisor.builder()
                .order(ToolCallingAdvisor.DEFAULT_ORDER - 1)
                .documentRetriever(authorizedRetriever(retrieve))
                .queryAugmenter(augmenter)
                .taskExecutor(Runnable::run)
                .scheduler(Schedulers.immediate());
            if (!queryTransformers.isEmpty()) {
                advisorBuilder.queryTransformers(guardedTransformers(queryTransformers));
            }
            if (!postProcessors.isEmpty()) {
                advisorBuilder.documentPostProcessors(postProcessors);
            }
            builder.advisors(new CitedRagAdvisor(advisorBuilder.build()));
        }

    }

}
