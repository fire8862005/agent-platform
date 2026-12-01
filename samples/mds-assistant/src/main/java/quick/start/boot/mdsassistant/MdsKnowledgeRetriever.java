package quick.start.boot.mdsassistant;

import java.util.List;
import java.util.Objects;
import org.springframework.ai.document.Document;

/**
 * MDS 知识库授权检索契约。
 * <p>
 * 调用者身份 {@link Reader} 必须由服务端已认证会话构造，检索实现须在数据查询阶段强制绑定租户与主体可见性过滤。
 */
@FunctionalInterface
interface MdsKnowledgeRetriever {

    List<Document> retrieve(Reader reader, String question);

    record Reader(String tenant, String subject) {

        public Reader {
            requireNonBlank(tenant, "tenant");
            requireNonBlank(subject, "subject");
        }

        private static void requireNonBlank(String value, String field) {
            if (value == null || value.isBlank()) {
                throw new IllegalArgumentException(field + " must not be blank");
            }
        }

    }

    /** 面向前端和调用方的脱敏公开来源投影，不含内部路径或租户元数据。 */
    record Reference(int citationIndex, String sourceId, String headingPath, String snippet) {

        public Reference {
            if (citationIndex < 1) {
                throw new IllegalArgumentException("citationIndex must be positive");
            }
            sourceId = Objects.requireNonNullElse(sourceId, "");
            headingPath = Objects.requireNonNullElse(headingPath, "");
            snippet = Objects.requireNonNullElse(snippet, "");
        }

    }

}
