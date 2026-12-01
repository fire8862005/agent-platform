package quick.start.boot.mdsassistant;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import javax.sql.DataSource;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.model.ollama.autoconfigure.OllamaEmbeddingProperties;
import org.springframework.ai.vectorstore.pgvector.PgVectorStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import quick.start.boot.agentplatform.springai.AgentClientFactory;
import quick.start.boot.agentplatform.springai.rag.ResilientDocumentPostProcessor;

/**
 * MDS 知识库条件装配：开启 {@code mds.knowledge.enabled=true} 后接入 PostgreSQL/pgvector 存储与 RAG 问答服务。
 * 内部文档通过外部路径配置加载，不随源码仓库分发。
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "mds.knowledge.enabled", havingValue = "true")
class MdsKnowledgeConfiguration {

    @Bean
    PgMdsKnowledgeStore pgMdsKnowledgeStore(EmbeddingModel embeddingModel,
            OllamaEmbeddingProperties embeddingProperties, @Value("${mds.knowledge.jdbc-url}") String jdbcUrl,
            @Value("${mds.knowledge.username:}") String username, @Value("${mds.knowledge.password:}") String password,
            @Value("${mds.knowledge.embedding-dimensions:1024}") int dimensions,
            @Value("${mds.knowledge.top-k:5}") int topK,
            @Value("${mds.knowledge.similarity-threshold:0.35}") double similarityThreshold,
            @Value("${mds.knowledge.hnsw-ef-search:100}") int hnswEfSearch,
            @Value("${mds.knowledge.iterative-scan:false}") boolean iterativeScan,
            @Value("${mds.knowledge.tenant:}") String bootstrapTenant,
            @Value("${mds.knowledge.version:v1}") String bootstrapVersion,
            @Value("${mds.knowledge.doc-path:}") String bootstrapDocPath,
            @Value("${mds.knowledge.doc-source-id:mds-sdd}") String bootstrapSourceId,
            @Value("${mds.knowledge.doc-probe:Equipment}") String bootstrapProbe) throws IOException {
        DataSource dataSource = new DriverManagerDataSource(jdbcUrl, username, password);
        String effectiveModel = resolveEmbeddingModelName(embeddingProperties);
        var options = new PgMdsKnowledgeStore.Options(PgVectorStore.PgIndexType.HNSW, topK, similarityThreshold, 512,
                64, hnswEfSearch, iterativeScan);
        PgMdsKnowledgeStore store = PgMdsKnowledgeStore.open(dataSource, embeddingModel, dimensions, effectiveModel,
                options);
        if (!bootstrapDocPath.isBlank() && !bootstrapTenant.isBlank()) {
            var release = new PgMdsKnowledgeStore.Release(bootstrapTenant, bootstrapVersion);
            var source = new PgMdsKnowledgeStore.DocxSource(bootstrapSourceId, Path.of(bootstrapDocPath), null,
                    bootstrapProbe);
            store.stageDocx(release, List.of(source));
            store.publish(release, null);
        }
        return store;
    }

    static String resolveEmbeddingModelName(OllamaEmbeddingProperties embeddingProperties) {
        Objects.requireNonNull(embeddingProperties, "embeddingProperties");
        String model = embeddingProperties.toOptions().getModel();
        if (model == null || model.isBlank()) {
            throw new IllegalStateException("spring.ai.ollama.embedding.model must not be blank");
        }
        return model.strip();
    }

    @Bean
    MdsKnowledgeQa mdsKnowledgeQa(AgentClientFactory factory, ChatModel chatModel, MdsKnowledgeRetriever retriever,
            @Value("${mds.knowledge.min-score:0.35}") double minScore,
            @Value("${mds.knowledge.max-documents:5}") int maxDocuments,
            @Value("${mds.planner.context-window:8192}") int contextWindow) {
        var guard = ResilientDocumentPostProcessor.builder()
            .name("mds-knowledge-score-guard")
            .minScore(minScore)
            .maxDocuments(maxDocuments)
            .build();
        return MdsKnowledgeQa.create(factory, chatModel, retriever, guard, contextWindow);
    }

}
