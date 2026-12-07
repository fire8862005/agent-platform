package quick.start.boot.agentplatform.demo.config;

import quick.start.boot.agentplatform.core.EvidenceRecord;
import quick.start.boot.agentplatform.core.RetrievalSource;
import quick.start.boot.agentplatform.springai.RetrievalEvidenceQueryAugmenter;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.SimpleVectorStore;
import org.springframework.ai.rag.retrieval.search.VectorStoreDocumentRetriever;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Lazy;
import org.springframework.ai.rag.advisor.RetrievalAugmentationAdvisor;
import org.springframework.ai.rag.generation.augmentation.ContextualQueryAugmenter;
import org.springframework.ai.rag.retrieval.search.DocumentRetriever;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.SyncTaskExecutor;

/** 本地语料仅演示原生 RAG 组合；生产检索器、权限和来源字段映射由业务选择。 */
@Configuration(proxyBeanMethods = false)
public class DemoRagConfiguration {

    @Bean
    @Lazy
    DocumentRetriever demoDocumentRetriever(EmbeddingModel embeddingModel) {
        var document = Document.builder()
            .id("support-manual#refund")
            .text("演示售后规则：收货后七天内可申请退货，退款按原支付渠道退回。")
            .metadata(Map.of("title", "演示售后手册"))
            .build();
        var store = SimpleVectorStore.builder(embeddingModel).build();
        store.add(List.of(document));
        return VectorStoreDocumentRetriever.builder().vectorStore(store).similarityThreshold(0.55).topK(1).build();
    }

    @Bean
    RetrievalAugmentationAdvisor demoRagAdvisor(@Lazy @Qualifier("demoDocumentRetriever") DocumentRetriever retriever) {
        var augmenter = ContextualQueryAugmenter.builder().allowEmptyContext(true).build();
        return RetrievalAugmentationAdvisor.builder()
            .documentRetriever(retriever)
            // 单路演示在当前线程检索；多路并发接入由 Spring 管理的 TaskExecutor。
            .taskExecutor(new SyncTaskExecutor())
            .queryAugmenter(new RetrievalEvidenceQueryAugmenter(augmenter,
                    source -> new RetrievalSource("demo-local", source.getId(), "support-manual", source.getId(),
                            "demo-support", source.getScore(), Map.of("title", source.getMetadata().get("title")),
                            EvidenceRecord.Status.SUCCEEDED, Instant.now(), 0)))
            .build();
    }

}
