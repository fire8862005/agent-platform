package quick.start.boot.mdsassistant;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.Query;
import quick.start.boot.agentplatform.springai.rag.HybridDocumentRetriever;
import quick.start.boot.agentplatform.springai.rag.ResilientDocumentPostProcessor;
import quick.start.boot.agentplatform.springai.rag.StructuredChunker;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * 面向 MES 设计文档（SDD）形态的确定性合成夹具回归测试。
 * <p>
 * 使用脱敏但结构等价的微型 {@code .docx} 语料（含跨一级模块同名二级标题、大表属性、接口表、术语缩写与私有权限节）， 离线验证单标题
 * {@code Hit@3}、{@code MRR@3}、全返回列表 {@code MRR}、无答案拒答率（{@code modelCalls == 0}）
 * 与租户/主体零泄漏率。本测试用于离线回归保护，不替代真实 PG/Embedding 与目标领域黄金集评测。
 */
class MdsKnowledgeBaselineTest {

    private static final String TENANT_A = "tenant-fab-a";

    private static final String TENANT_B = "tenant-fab-b";

    private static final MdsKnowledgeRetriever.Reader ALICE_A = new MdsKnowledgeRetriever.Reader(TENANT_A, "alice");

    private static final MdsKnowledgeRetriever.Reader BOB_A = new MdsKnowledgeRetriever.Reader(TENANT_A, "bob");

    private static final MdsKnowledgeRetriever.Reader ALICE_B = new MdsKnowledgeRetriever.Reader(TENANT_B, "alice");

    @TempDir
    Path tempDir;

    @Test
    void measuresRetrievalMetricsRefusalAccuracyAndTenantIsolationOnStructuredSddCorpus() throws Exception {
        Path publicDoc = writeDomainSddFixture(tempDir.resolve("mes-sdd-public.docx"));
        Path alicePrivateDoc = writePrivateFixture(tempDir.resolve("mes-sdd-alice-private.docx"), "alice-secret",
                "Equipment", "内部排障", "仅 Alice 可见的机台调试密钥说明 ALICE-DIAG-999。");
        Path tenantBDoc = writePrivateFixture(tempDir.resolve("mes-sdd-tenant-b.docx"), "tenant-b-sdd", "Equipment",
                "异常处理", "Tenant B 专属机台异常处理代码 TENANTB-ERR-888。");

        var index = new AuthorizedHybridIndex();
        index.ingestDocx(TENANT_A, null, "mes-sdd-v2.4", publicDoc);
        index.ingestDocx(TENANT_A, "alice", "alice-private", alicePrivateDoc);
        index.ingestDocx(TENANT_B, null, "tenant-b-sdd", tenantBDoc);

        List<EvalCase> answerableCases = List.of(
                new EvalCase("q1", ALICE_A, "Equipment 异常处理返回什么错误码？", "Equipment > 异常处理"),
                new EvalCase("q2", ALICE_A, "Capability 异常处理怎么处理？", "Capability > 异常处理"),
                new EvalCase("q3", ALICE_A, "Transport Equipment 异常处理规则是什么？", "Transport Equipment > 异常处理"),
                new EvalCase("q4", ALICE_A, "Fab & Area 异常处理如何拦截？", "Fab & Area > 异常处理"),
                new EvalCase("q5", ALICE_A, "Equipment 对象属性定义里的 LoadMode 是什么？", "Equipment > 对象属性定义"),
                new EvalCase("q6", ALICE_A, "Equipment 对象属性定义中的 AccessMode 说明", "Equipment > 对象属性定义"),
                new EvalCase("q7", ALICE_A, "Equipment 接口列表里 TX_EQP_STATE_CHG 对应什么接口？", "Equipment > 接口列表"),
                new EvalCase("q8", ALICE_A, "Capability 接口列表 TX_CAP_BIND 的用途", "Capability > 接口列表"),
                new EvalCase("q9", ALICE_A, "EDC 缩写的释义是什么？", "简介 > 定义、首字母缩写词和缩略语"),
                new EvalCase("q10", ALICE_A, "Q-Time 缩略语代表什么？", "简介 > 定义、首字母缩写词和缩略语"),
                new EvalCase("q11", ALICE_A, "Sorter Action Code 的配置说明", "Equipment > 功能设计"),
                new EvalCase("q12", ALICE_A, "ALICE-DIAG-999 调试密钥说明", "Equipment > 内部排障"));

        var ranks = new ArrayList<Integer>(answerableCases.size());
        for (EvalCase testCase : answerableCases) {
            List<Document> docs = index.retrieve(testCase.reader(), testCase.question());
            ranks.add(findExpectedHeadingRank(docs, testCase.expectedHeadingPath()));
        }
        RetrievalMetrics metrics = computeMetrics(ranks, 3);
        assertThat(metrics.hitRateAtK()).as("single-heading Hit@3 on synthetic SDD fixture")
            .isGreaterThanOrEqualTo(0.90);
        assertThat(metrics.mrrAtK()).as("single-heading MRR@3 on synthetic SDD fixture").isGreaterThanOrEqualTo(0.85);
        assertThat(metrics.fullMrr()).as("single-heading full MRR on synthetic SDD fixture")
            .isGreaterThanOrEqualTo(metrics.mrrAtK());

        // 无答案样本：验证 100% 触发安全拒答且 modelCalls == 0
        var modelCalls = new AtomicInteger();
        ChatModel model = prompt -> {
            modelCalls.incrementAndGet();
            return new ChatResponse(List.of(new Generation(new AssistantMessage("不应生成"))));
        };
        var scoreGuard = ResilientDocumentPostProcessor.builder().minScore(0.025).maxDocuments(4).build();
        var qa = MdsKnowledgeQa.create(MdsKnowledgeQaTest.testFactory(), model, index, scoreGuard, 8192);
        List<String> unanswerableQuestions = List.of("员工年度绩效奖金如何发放？", "公司食堂午饭刷卡折扣标准", "海外差旅机票舱位报销上限", "法定节假日加班工资倍数规定");
        for (String question : unanswerableQuestions) {
            var outcome = qa.ask(ALICE_A, question, List.of());
            assertThat(outcome).isInstanceOf(MdsKnowledgeQa.Outcome.Refused.class);
            assertThat(((MdsKnowledgeQa.Outcome.Refused) outcome).code()).isEqualTo(MdsKnowledgeQa.NO_EVIDENCE_CODE);
        }
        assertThat(modelCalls).hasValue(0);

        // 权限与租户隔离样本：验证 0 泄漏
        assertThat(index.retrieve(BOB_A, "ALICE-DIAG-999 调试密钥说明"))
            .noneMatch(d -> "alice-private".equals(d.getMetadata().get("source")));
        assertThat(index.retrieve(ALICE_B, "ALICE-DIAG-999 调试密钥说明"))
            .noneMatch(d -> "alice-private".equals(d.getMetadata().get("source")));
        assertThat(index.retrieve(ALICE_A, "TENANTB-ERR-888 异常处理"))
            .noneMatch(d -> "tenant-b-sdd".equals(d.getMetadata().get("source")));
        assertThat(index.retrieve(ALICE_B, "EQP-ERR-01 异常处理"))
            .noneMatch(d -> "mes-sdd-v2.4".equals(d.getMetadata().get("source")));
    }

    @Test
    void distinguishesMrrAtCutoffFromFullMrrWhenRelevantRankExceedsCutoff() {
        RetrievalMetrics metrics = computeMetrics(List.of(4), 3);

        assertThat(metrics.hitRateAtK()).isEqualTo(0.0);
        assertThat(metrics.mrrAtK()).isEqualTo(0.0);
        assertThat(metrics.fullMrr()).isEqualTo(0.25);
    }

    private static RetrievalMetrics computeMetrics(List<Integer> ranks, int cutoff) {
        if (ranks.isEmpty()) {
            return new RetrievalMetrics(0.0, 0.0, 0.0);
        }
        int hitsAtK = 0;
        double mrrAtKSum = 0.0;
        double fullMrrSum = 0.0;
        for (int rank : ranks) {
            if (rank >= 1) {
                fullMrrSum += 1.0 / rank;
                if (rank <= cutoff) {
                    hitsAtK++;
                    mrrAtKSum += 1.0 / rank;
                }
            }
        }
        double total = ranks.size();
        return new RetrievalMetrics(hitsAtK / total, mrrAtKSum / total, fullMrrSum / total);
    }

    private record RetrievalMetrics(double hitRateAtK, double mrrAtK, double fullMrr) {
    }

    private static int findExpectedHeadingRank(List<Document> docs, String expectedHeadingPath) {
        for (int i = 0; i < docs.size(); i++) {
            if (expectedHeadingPath.equals(docs.get(i).getMetadata().get("headingPath"))) {
                return i + 1;
            }
        }
        return -1;
    }

    private record EvalCase(String id, MdsKnowledgeRetriever.Reader reader, String question,
            String expectedHeadingPath) {
    }

    /** 离线确定性双路混合检索夹具（词法 BM25 风格 + 确定性字符 n-gram 向量 + RRF），严格在召回前执行租户/主体过滤。 */
    private static final class AuthorizedHybridIndex implements MdsKnowledgeRetriever {

        private final List<IndexedChunk> chunks = new ArrayList<>();

        private final PgMdsKnowledgeStoreTest.DeterministicEmbeddingModel embeddings = new PgMdsKnowledgeStoreTest.DeterministicEmbeddingModel(
                512);

        void ingestDocx(String tenant, String subject, String sourceId, Path path) throws IOException {
            DocxBlockParser.ParsedDocx parsed = DocxBlockParser.parse(path);
            var chunker = StructuredChunker.builder().maxTokens(256).overlapTokens(32).build();
            for (StructuredChunker.Chunk chunk : chunker.split(sourceId, parsed.blocks())) {
                String headingPath = String.join(" > ", chunk.headingPath());
                Document doc = Document.builder()
                    .id(tenant + ":" + chunk.id())
                    .text(chunk.content())
                    .metadata(Map.of("source", sourceId, "headingPath", headingPath))
                    .build();
                chunks.add(new IndexedChunk(tenant, subject, doc, embeddings.embed(doc), tokenize(chunk.content())));
            }
        }

        @Override
        public List<Document> retrieve(Reader reader, String question) {
            List<IndexedChunk> visible = chunks.stream()
                .filter(c -> c.tenant().equals(reader.tenant()))
                .filter(c -> c.subject() == null || c.subject().equals(reader.subject()))
                .toList();
            if (visible.isEmpty()) {
                return List.of();
            }
            var hybrid = HybridDocumentRetriever.builder()
                .branch("lexical", q -> lexicalSearch(visible, q.text()), 1.2)
                .branch("vector", q -> vectorSearch(visible, q.text()), 1.0)
                .branchTimeout(Duration.ofSeconds(2))
                .maxDocuments(5)
                .build();
            return hybrid.retrieve(new Query(question));
        }

        private List<Document> lexicalSearch(List<IndexedChunk> visible, String query) {
            Set<String> queryTokens = tokenize(query);
            if (queryTokens.isEmpty()) {
                return List.of();
            }
            return visible.stream()
                .map(c -> Map.entry(c.document(), overlapScore(queryTokens, c.tokens())))
                .filter(e -> e.getValue() >= 0.25)
                .sorted(Comparator.<Map.Entry<Document, Double>>comparingDouble(Map.Entry::getValue).reversed())
                .limit(10)
                .map(e -> e.getKey().mutate().score(e.getValue()).build())
                .toList();
        }

        private List<Document> vectorSearch(List<IndexedChunk> visible, String query) {
            float[] qVec = embeddings.embed(new Document(query));
            return visible.stream()
                .map(c -> Map.entry(c.document(), cosine(qVec, c.vector())))
                .filter(e -> e.getValue() >= 0.35)
                .sorted(Comparator.<Map.Entry<Document, Double>>comparingDouble(Map.Entry::getValue).reversed())
                .limit(10)
                .map(e -> e.getKey().mutate().score(e.getValue()).build())
                .toList();
        }

        private static double overlapScore(Set<String> queryTokens, Set<String> docTokens) {
            long hits = queryTokens.stream().filter(docTokens::contains).count();
            return (double) hits / queryTokens.size();
        }

        private static double cosine(float[] a, float[] b) {
            double dot = 0.0;
            for (int i = 0; i < a.length; i++) {
                dot += a[i] * b[i];
            }
            return dot;
        }

        private static Set<String> tokenize(String text) {
            var tokens = new HashSet<String>();
            if (text == null) {
                return tokens;
            }
            String lower = text.toLowerCase(Locale.ROOT);
            var ascii = new StringBuilder();
            for (int i = 0; i < lower.length(); i++) {
                char c = lower.charAt(i);
                if (Character.isLetterOrDigit(c) && c < 128 || c == '_' || c == '-') {
                    ascii.append(c);
                }
                else {
                    flushAscii(ascii, tokens);
                    if (Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN) {
                        tokens.add(String.valueOf(c));
                        if (i + 1 < lower.length()
                                && Character.UnicodeScript.of(lower.charAt(i + 1)) == Character.UnicodeScript.HAN) {
                            tokens.add(lower.substring(i, i + 2));
                        }
                    }
                }
            }
            flushAscii(ascii, tokens);
            return tokens;
        }

        private static void flushAscii(StringBuilder ascii, Set<String> tokens) {
            if (ascii.length() >= 2) {
                tokens.add(ascii.toString());
            }
            ascii.setLength(0);
        }

        private record IndexedChunk(String tenant, String subject, Document document, float[] vector,
                Set<String> tokens) {
        }

    }

    private static Path writeDomainSddFixture(Path target) throws IOException {
        String xml = """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                  <w:body>
                    <w:p><w:pPr><w:pStyle w:val="1"/></w:pPr><w:r><w:t>简介</w:t></w:r></w:p>
                    <w:p><w:pPr><w:pStyle w:val="2"/></w:pPr><w:r><w:t>定义、首字母缩写词和缩略语</w:t></w:r></w:p>
                    <w:tbl>
                      <w:tr><w:tc><w:p><w:r><w:t>术语、缩写</w:t></w:r></w:p></w:tc><w:tc><w:p><w:r><w:t>释义</w:t></w:r></w:p></w:tc></w:tr>
                      <w:tr><w:tc><w:p><w:r><w:t>EDC</w:t></w:r></w:p></w:tc><w:tc><w:p><w:r><w:t>Engineering Data Collection 工程数据采集</w:t></w:r></w:p></w:tc></w:tr>
                      <w:tr><w:tc><w:p><w:r><w:t>Q-Time</w:t></w:r></w:p></w:tc><w:tc><w:p><w:r><w:t>Queue Time 晶圆在工序间的等待时间管控</w:t></w:r></w:p></w:tc></w:tr>
                    </w:tbl>
                    <w:p><w:pPr><w:pStyle w:val="1"/></w:pPr><w:r><w:t>Fab &amp; Area</w:t></w:r></w:p>
                    <w:p><w:pPr><w:pStyle w:val="2"/></w:pPr><w:r><w:t>异常处理</w:t></w:r></w:p>
                    <w:p><w:r><w:t>厂区或区域下仍挂载有效机台时，禁止删除 Fab 或 Area，返回 FAB-ERR-04。</w:t></w:r></w:p>
                    <w:p><w:pPr><w:pStyle w:val="1"/></w:pPr><w:r><w:t>Equipment</w:t></w:r></w:p>
                    <w:p><w:pPr><w:pStyle w:val="2"/></w:pPr><w:r><w:t>功能设计</w:t></w:r></w:p>
                    <w:p><w:r><w:t>创建带 Sorter Action Code 的 Equipment 时需在机台属性中绑定分选动作码。</w:t></w:r></w:p>
                    <w:p><w:pPr><w:pStyle w:val="2"/></w:pPr><w:r><w:t>异常处理</w:t></w:r></w:p>
                    <w:p><w:r><w:t>机台状态处于 Down 或 Hold 时禁止进账，返回错误码 EQP-ERR-01。</w:t></w:r></w:p>
                    <w:p><w:pPr><w:pStyle w:val="2"/></w:pPr><w:r><w:t>对象属性定义</w:t></w:r></w:p>
                    <w:tbl>
                      <w:tr><w:tc><w:p><w:r><w:t>Attribute</w:t></w:r></w:p></w:tc><w:tc><w:p><w:r><w:t>Description</w:t></w:r></w:p></w:tc></w:tr>
                      <w:tr><w:tc><w:p><w:r><w:t>LoadMode</w:t></w:r></w:p></w:tc><w:tc><w:p><w:r><w:t>定义端口上料模式，可选 Input、Output 或 InOut</w:t></w:r></w:p></w:tc></w:tr>
                      <w:tr><w:tc><w:p><w:r><w:t>AccessMode</w:t></w:r></w:p></w:tc><w:tc><w:p><w:r><w:t>定义机台访问模式，区分 Auto 与 Manual 切换权限</w:t></w:r></w:p></w:tc></w:tr>
                    </w:tbl>
                    <w:p><w:pPr><w:pStyle w:val="2"/></w:pPr><w:r><w:t>接口列表</w:t></w:r></w:p>
                    <w:tbl>
                      <w:tr><w:tc><w:p><w:r><w:t>TX Name</w:t></w:r></w:p></w:tc><w:tc><w:p><w:r><w:t>描述</w:t></w:r></w:p></w:tc></w:tr>
                      <w:tr><w:tc><w:p><w:r><w:t>TX_EQP_STATE_CHG</w:t></w:r></w:p></w:tc><w:tc><w:p><w:r><w:t>变更机台运行状态并同步记录状态切换日志</w:t></w:r></w:p></w:tc></w:tr>
                    </w:tbl>
                    <w:p><w:pPr><w:pStyle w:val="1"/></w:pPr><w:r><w:t>Transport Equipment</w:t></w:r></w:p>
                    <w:p><w:pPr><w:pStyle w:val="2"/></w:pPr><w:r><w:t>异常处理</w:t></w:r></w:p>
                    <w:p><w:r><w:t>搬运设备未关联目标机台端口时中断派单，返回 TR-ERR-03。</w:t></w:r></w:p>
                    <w:p><w:pPr><w:pStyle w:val="1"/></w:pPr><w:r><w:t>Capability</w:t></w:r></w:p>
                    <w:p><w:pPr><w:pStyle w:val="2"/></w:pPr><w:r><w:t>异常处理</w:t></w:r></w:p>
                    <w:p><w:r><w:t>能力组未配置任何有效机台时拒绝绑定，返回 CAP-ERR-02。</w:t></w:r></w:p>
                    <w:p><w:pPr><w:pStyle w:val="2"/></w:pPr><w:r><w:t>接口列表</w:t></w:r></w:p>
                    <w:tbl>
                      <w:tr><w:tc><w:p><w:r><w:t>TX Name</w:t></w:r></w:p></w:tc><w:tc><w:p><w:r><w:t>描述</w:t></w:r></w:p></w:tc></w:tr>
                      <w:tr><w:tc><w:p><w:r><w:t>TX_CAP_BIND</w:t></w:r></w:p></w:tc><w:tc><w:p><w:r><w:t>将加工能力组绑定到指定 Equipment 资源</w:t></w:r></w:p></w:tc></w:tr>
                    </w:tbl>
                  </w:body>
                </w:document>
                """;
        return writeDocx(target, xml);
    }

    private static Path writePrivateFixture(Path target, String ignoredId, String h1, String h2, String body)
            throws IOException {
        String xml = """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                  <w:body>
                    <w:p><w:pPr><w:pStyle w:val="1"/></w:pPr><w:r><w:t>%s</w:t></w:r></w:p>
                    <w:p><w:pPr><w:pStyle w:val="2"/></w:pPr><w:r><w:t>%s</w:t></w:r></w:p>
                    <w:p><w:r><w:t>%s</w:t></w:r></w:p>
                  </w:body>
                </w:document>
                """.formatted(h1, h2, body);
        return writeDocx(target, xml);
    }

    private static Path writeDocx(Path target, String xml) throws IOException {
        try (OutputStream out = Files.newOutputStream(target); ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("word/document.xml"));
            zip.write(xml.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return target;
    }

}
