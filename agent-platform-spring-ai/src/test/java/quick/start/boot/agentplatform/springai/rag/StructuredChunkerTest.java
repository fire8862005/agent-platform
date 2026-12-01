package quick.start.boot.agentplatform.springai.rag;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.ai.content.MediaContent;
import org.springframework.ai.document.Document;
import org.springframework.ai.tokenizer.JTokkitTokenCountEstimator;
import org.springframework.ai.tokenizer.TokenCountEstimator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class StructuredChunkerTest {

    private static final TokenCountEstimator CHAR_ESTIMATOR = new TokenCountEstimator() {

        @Override
        public int estimate(String text) {
            return text == null ? 0 : text.length();
        }

        @Override
        public int estimate(MediaContent content) {
            return 0;
        }

        @Override
        public int estimate(Iterable<MediaContent> contents) {
            return 0;
        }

    };

    @Test
    void prefixesHeadingPathAndPreservesOverlapAcrossParagraphSplits() {
        var chunker = StructuredChunker.builder()
            .tokenEstimator(CHAR_ESTIMATOR)
            .maxTokens(45)
            .overlapTokens(14)
            .build();

        var block = StructuredChunker.Block.paragraph(List.of("报销制度", "差旅标准"),
                "一线城市住宿标准600元。二线城市住宿标准450元。超标部分需部门总监特批。交通费凭电子发票实报实销。", Map.of("knowledgeBaseId", "hr-kb"));

        List<StructuredChunker.Chunk> chunks = chunker.split("doc-hr-1", List.of(block));

        assertThat(chunks.size()).isGreaterThanOrEqualTo(2);
        assertThat(chunks).allSatisfy(chunk -> {
            assertThat(chunk.content()).startsWith("[报销制度 > 差旅标准]\n");
            assertThat(chunk.content().length()).isLessThanOrEqualTo(45);
            assertThat(chunk.metadata()).containsEntry("documentId", "doc-hr-1")
                .containsEntry("knowledgeBaseId", "hr-kb")
                .containsEntry("headingPath", "报销制度 > 差旅标准");
        });
        // 验证相邻切片之间存在重叠句
        String firstBody = chunks.get(0).content().substring("[报销制度 > 差旅标准]\n".length());
        String secondBody = chunks.get(1).content().substring("[报销制度 > 差旅标准]\n".length());
        String[] firstSentences = firstBody.split("\n");
        assertThat(secondBody).contains(firstSentences[firstSentences.length - 1]);

        Document doc = chunks.get(0).toDocument();
        assertThat(doc.getId()).isEqualTo("doc-hr-1#0");
        assertThat(doc.getText()).isEqualTo(chunks.get(0).content());
    }

    @Test
    void repeatsMarkdownTableHeaderOnEverySplitChunk() {
        var chunker = StructuredChunker.builder().tokenEstimator(CHAR_ESTIMATOR).maxTokens(75).overlapTokens(0).build();

        String table = """
                | 城市等级 | 住宿上限 | 餐补 |
                | --- | --- | --- |
                | 一线 | 600 | 120 |
                | 二线 | 450 | 100 |
                | 三线 | 350 | 80 |
                | 县域 | 260 | 60 |
                """;
        var block = StructuredChunker.Block.table(List.of("费用表"), table);

        List<StructuredChunker.Chunk> chunks = chunker.split("doc-table", List.of(block));

        assertThat(chunks.size()).isGreaterThanOrEqualTo(2);
        assertThat(chunks).allSatisfy(chunk -> {
            assertThat(chunk.content()).startsWith("[费用表]\n| 城市等级 | 住宿上限 | 餐补 |\n| --- | --- | --- |\n");
            assertThat(chunk.content().length()).isLessThanOrEqualTo(75);
        });
        assertThat(String.join("\n", chunks.stream().map(StructuredChunker.Chunk::content).toList()))
            .contains("| 一线 | 600 | 120 |")
            .contains("| 县域 | 260 | 60 |");
    }

    @Test
    void keepsSmallCodeBlockIntactAndSplitsLargeFencedCodeAtLineBoundaries() {
        var chunker = StructuredChunker.builder().tokenEstimator(CHAR_ESTIMATOR).maxTokens(70).overlapTokens(0).build();

        var smallCode = StructuredChunker.Block.code(List.of("示例"), "```java\nint a = 1;\n```");
        List<StructuredChunker.Chunk> smallChunks = chunker.split("doc-code-1", List.of(smallCode));
        assertThat(smallChunks).hasSize(1);
        assertThat(smallChunks.get(0).content()).isEqualTo("[示例]\n```java\nint a = 1;\n```");

        String largeCode = """
                ```java
                int first = 100;
                int second = 200;
                int third = 300;
                int fourth = 400;
                ```
                """;
        List<StructuredChunker.Chunk> largeChunks = chunker.split("doc-code-2",
                List.of(StructuredChunker.Block.code(List.of("示例"), largeCode)));

        assertThat(largeChunks.size()).isGreaterThanOrEqualTo(2);
        assertThat(largeChunks).allSatisfy(chunk -> {
            assertThat(chunk.content()).startsWith("[示例]\n```java\n");
            assertThat(chunk.content()).endsWith("\n```");
            assertThat(chunk.content().length()).isLessThanOrEqualTo(70);
        });
    }

    @Test
    void generatesParentChildChunksWithSingleHeadingPrefixAndValidParentLinks() {
        var chunker = StructuredChunker.builder()
            .tokenEstimator(CHAR_ESTIMATOR)
            .maxTokens(80)
            .overlapTokens(10)
            .build();

        var block = StructuredChunker.Block.paragraph(List.of("制度", "考勤"),
                "工作日弹性打卡窗口为九点至十点。迟到超过三十分钟按事假折算。每月允许两次补卡申请。跨月补卡需主管审批并附说明。");

        StructuredChunker.ParentChildResult result = chunker.splitParentChild("doc-att", List.of(block), 40, 8);

        assertThat(result.parents()).isNotEmpty();
        assertThat(result.children().size()).isGreaterThan(result.parents().size());
        var parentIds = result.parents().stream().map(StructuredChunker.Chunk::id).toList();
        assertThat(result.children()).allSatisfy(child -> {
            assertThat(child.parentId()).isIn(parentIds);
            assertThat(child.metadata()).containsEntry("parentId", child.parentId());
            // 子块前缀只能出现一次，不能重复叠加父块标题前缀
            assertThat(child.content()).startsWith("[制度 > 考勤]\n");
            assertThat(child.content().indexOf("[制度 > 考勤]", 1)).isEqualTo(-1);
        });
    }

    @Test
    void neverSplitsSupplementaryUnicodeSurrogatePairsUnderTightBudget() {
        var estimator = new JTokkitTokenCountEstimator();
        var chunker = StructuredChunker.builder().tokenEstimator(estimator).maxTokens(16).overlapTokens(0).build();
        String glyph = new String(Character.toChars(0x20BB7));
        String raw = "a" + glyph.repeat(25);

        List<StructuredChunker.Chunk> plainChunks = chunker.split("doc-unicode",
                List.of(StructuredChunker.Block.paragraph(List.of(), raw)));
        assertThat(plainChunks).isNotEmpty();
        assertThat(plainChunks).allSatisfy(chunk -> {
            assertThat(StandardCharsets.UTF_8.newEncoder().canEncode(chunk.content())).isTrue();
            assertThat(estimator.estimate(chunk.content())).isLessThanOrEqualTo(16);
        });
        assertThat(String.join("", plainChunks.stream().map(StructuredChunker.Chunk::content).toList())).isEqualTo(raw);

        List<StructuredChunker.Chunk> headedChunks = chunker.split("doc-unicode-headed",
                List.of(StructuredChunker.Block.paragraph(List.of("标题"), raw)));
        assertThat(headedChunks).isNotEmpty();
        assertThat(headedChunks).allSatisfy(chunk -> {
            assertThat(chunk.content()).startsWith("[标题]\n");
            assertThat(StandardCharsets.UTF_8.newEncoder().canEncode(chunk.content())).isTrue();
            assertThat(estimator.estimate(chunk.content())).isLessThanOrEqualTo(16);
        });
        String restored = String.join("",
                headedChunks.stream().map(chunk -> chunk.content().substring("[标题]\n".length())).toList());
        assertThat(restored).isEqualTo(raw);
    }

    @Test
    void supportsDefaultJTokkitEstimatorAndRejectsInvalidBudgets() {
        var defaultChunker = StructuredChunker.builder().build();
        List<StructuredChunker.Chunk> chunks = defaultChunker.split("doc-default",
                List.of(StructuredChunker.Block.paragraph(List.of("概览"), "企业知识库默认使用 JTokkit 估算 Token 预算。")));
        assertThat(chunks).hasSize(1);

        var tightChunker = StructuredChunker.builder()
            .tokenEstimator(CHAR_ESTIMATOR)
            .maxTokens(16)
            .overlapTokens(0)
            .build();
        assertThatThrownBy(() -> tightChunker.split("doc-tight",
                List.of(StructuredChunker.Block.paragraph(List.of("超长一级章节标题名称", "超长二级章节标题"), "正文"))))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("headingPath");

        assertThatThrownBy(() -> StructuredChunker.builder().maxTokens(8)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> StructuredChunker.builder().maxTokens(32).overlapTokens(32).build())
            .isInstanceOf(IllegalArgumentException.class);
    }

}
