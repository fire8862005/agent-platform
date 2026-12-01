package quick.start.boot.agentplatform.knowledge.pgvector;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.regex.Pattern;
import org.springframework.ai.vectorstore.pgvector.PgVectorStore;
import org.springframework.core.io.ClassPathResource;

/**
 * PostgreSQL + pgvector 知识发布仓库的唯一权威 DDL 渲染入口。
 * <p>
 * 仅支持 {@link PgVectorStore.PgIndexType#NONE} 与
 * {@link PgVectorStore.PgIndexType#HNSW}；生产环境应通过迁移工具显式执行渲染后的 SQL，仓库构造阶段本身不执行 DDL。
 */
public final class PgVectorKnowledgeSchema {

    private static final String TEMPLATE_RESOURCE = "agent-knowledge-pgvector-schema.sql";

    private static final Pattern IDENTIFIER = Pattern.compile("^[a-z_][a-z0-9_]{0,39}$");

    private static final String TEMPLATE = loadTemplate();

    private PgVectorKnowledgeSchema() {
    }

    public static String renderSql(String schemaName, String tablePrefix, int dimensions,
            PgVectorStore.PgIndexType indexType) {
        validateIdentifier(schemaName, "schemaName");
        validateIdentifier(tablePrefix, "tablePrefix");
        if (dimensions <= 0) {
            throw new IllegalArgumentException("dimensions must be positive");
        }
        validateIndexType(indexType);
        String indexDdl = indexType == PgVectorStore.PgIndexType.HNSW
                ? "\nCREATE INDEX IF NOT EXISTS \"" + tablePrefix + "_vectors_index\" ON \"" + schemaName + "\".\""
                        + tablePrefix + "_vectors\" USING hnsw (embedding vector_cosine_ops);\n"
                : "";
        return TEMPLATE.replace("${schema}", schemaName)
            .replace("${prefix}", tablePrefix)
            .replace("${dimensions}", Integer.toString(dimensions))
            .replace("${index_ddl}", indexDdl);
    }

    static void validateIdentifier(String value, String field) {
        if (value == null || !IDENTIFIER.matcher(value).matches()) {
            throw new IllegalArgumentException(field + " must match ^[a-z_][a-z0-9_]{0,39}$: " + value);
        }
    }

    static void validateIndexType(PgVectorStore.PgIndexType indexType) {
        Objects.requireNonNull(indexType, "indexType");
        if (indexType != PgVectorStore.PgIndexType.NONE && indexType != PgVectorStore.PgIndexType.HNSW) {
            throw new IllegalArgumentException("unsupported pgvector index type: " + indexType);
        }
    }

    static String quoteQualified(String schemaName, String tableName) {
        return "\"" + schemaName + "\".\"" + tableName + "\"";
    }

    private static String loadTemplate() {
        try {
            return new ClassPathResource(TEMPLATE_RESOURCE).getContentAsString(StandardCharsets.UTF_8);
        }
        catch (IOException error) {
            throw new UncheckedIOException("failed to load schema template: " + TEMPLATE_RESOURCE, error);
        }
    }

}
