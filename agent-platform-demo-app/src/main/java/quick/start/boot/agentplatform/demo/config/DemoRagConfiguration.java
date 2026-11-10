package quick.start.boot.agentplatform.demo.config;

import quick.start.boot.agentplatform.core.EvidenceRecord;
import quick.start.boot.agentplatform.core.RetrievalSource;
import quick.start.boot.agentplatform.springai.AgentRequestContext;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.ai.document.Document;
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
    RetrievalAugmentationAdvisor demoRagAdvisor() {
        var document = Document.builder()
            .id("support-manual#refund")
            .text("演示售后规则：收货后七天内可申请退货，退款按原支付渠道退回。")
            .metadata(Map.of("title", "演示售后手册"))
            .build();
        DocumentRetriever retriever = query -> query.text().contains("退货") || query.text().contains("退款")
                ? List.of(document) : List.of();
        var augmenter = ContextualQueryAugmenter.builder().allowEmptyContext(true).build();
        return RetrievalAugmentationAdvisor.builder()
            .documentRetriever(retriever)
            // 本地样例无阻塞 IO；真实并发检索使用由 Spring 管理的 TaskExecutor。
            .taskExecutor(new SyncTaskExecutor())
            .queryAugmenter((query, documents) -> {
                var execution = AgentRequestContext.fromContext(query.context());
                // 在合并、过滤和重排后记录最终交给增强器的来源，而非所有候选文档。
                for (var source : documents) {
                    execution.record(new RetrievalSource("demo-local", source.getId(), "support-manual", source.getId(),
                            "demo-support", source.getScore(), Map.of("title", source.getMetadata().get("title")),
                            EvidenceRecord.Status.SUCCEEDED, Instant.now(), 0));
                }
                return augmenter.augment(query, documents);
            })
            .build();
    }

}
