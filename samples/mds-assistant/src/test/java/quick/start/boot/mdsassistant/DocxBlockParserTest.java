package quick.start.boot.mdsassistant;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import quick.start.boot.agentplatform.springai.rag.StructuredChunker;
import static org.assertj.core.api.Assertions.assertThat;

class DocxBlockParserTest {

    @TempDir
    Path tempDir;

    @Test
    void parsesHeadingsMergedTablesGlossarySkipsEmptyTablesAndFeedsStructuredChunker() throws Exception {
        Path docx = writeSyntheticSddDocx(tempDir.resolve("synthetic-sdd.docx"));

        DocxBlockParser.ParsedDocx parsed = DocxBlockParser.parse(docx);

        assertThat(parsed.stats().skippedEmptyTables()).isEqualTo(1);
        assertThat(parsed.stats().imageCount()).isEqualTo(1);
        assertThat(parsed.glossary()).containsExactly(new DocxBlockParser.GlossaryEntry("EQP", "机台设备"),
                new DocxBlockParser.GlossaryEntry("EDC", "工程数据采集"));

        List<StructuredChunker.Block> blocks = parsed.blocks();
        assertThat(blocks).anySatisfy(block -> {
            assertThat(block.kind()).isEqualTo(StructuredChunker.BlockKind.PARAGRAPH);
            assertThat(block.headingPath()).containsExactly("Equipment", "异常处理");
            assertThat(block.content()).contains("机台状态异常时禁止进账");
        });
        assertThat(blocks).anySatisfy(block -> {
            assertThat(block.kind()).isEqualTo(StructuredChunker.BlockKind.PARAGRAPH);
            assertThat(block.headingPath()).containsExactly("Capability", "异常处理");
            assertThat(block.content()).contains("能力组为空时拒绝绑定");
        });
        assertThat(blocks).anySatisfy(block -> {
            assertThat(block.kind()).isEqualTo(StructuredChunker.BlockKind.TABLE);
            assertThat(block.headingPath()).containsExactly("Equipment", "对象属性定义");
            assertThat(block.content()).contains("| Mode | Field | Desc |");
            assertThat(block.content()).contains("| Auto | PortType | 端口类型 |");
            assertThat(block.content()).contains("| Auto | LoadMode | 上料模式 |");
        });

        var chunker = StructuredChunker.builder().maxTokens(64).overlapTokens(8).build();
        List<StructuredChunker.Chunk> chunks = chunker.split("synthetic-sdd", blocks);
        assertThat(chunks).isNotEmpty();
        assertThat(chunks).anyMatch(c -> c.content().startsWith("[Equipment > 异常处理]\n"));
        assertThat(chunks).anyMatch(c -> c.content().startsWith("[Capability > 异常处理]\n"));
        List<StructuredChunker.Chunk> tableChunks = chunks.stream()
            .filter(c -> c.headingPath().equals(List.of("Equipment", "对象属性定义")))
            .toList();
        assertThat(tableChunks).hasSizeGreaterThanOrEqualTo(2);
        assertThat(tableChunks).allSatisfy(c -> assertThat(c.content()).contains("| Mode | Field | Desc |"));
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "MDS_LOCAL_DOCX_PATH", matches = ".+")
    void parsesLocalRealDocxIntoValidUtf8StructuredChunks() throws Exception {
        Path realDocx = Path.of(System.getenv("MDS_LOCAL_DOCX_PATH"));
        DocxBlockParser.ParsedDocx parsed = DocxBlockParser.parse(realDocx);

        assertThat(parsed.blocks()).isNotEmpty();
        assertThat(parsed.stats().tableCount()).isGreaterThan(0);

        var chunker = StructuredChunker.builder().maxTokens(512).overlapTokens(64).build();
        List<StructuredChunker.Chunk> chunks = chunker.split("local-sdd", parsed.blocks());
        assertThat(chunks).isNotEmpty();
        assertThat(chunks).allSatisfy(chunk -> {
            assertThat(chunk.content()).isNotBlank();
            assertThat(StandardCharsets.UTF_8.newEncoder().canEncode(chunk.content())).isTrue();
        });
    }

    @Test
    void resolvesCustomStyleOutlineLevelsInheritedStylesDirectParagraphOutlineAndIgnoresBodyOrToc() throws Exception {
        Path docx = tempDir.resolve("custom-outline.docx");
        String ns = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";
        String docXml = """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <w:document xmlns:w="%s">
                  <w:body>
                    <w:p><w:pPr><w:pStyle w:val="TOC10"/></w:pPr><w:r><w:t>目录条目不应成标题</w:t></w:r></w:p>
                    <w:p><w:pPr><w:pStyle w:val="CustomHeading"/></w:pPr><w:r><w:t>Equipment</w:t></w:r></w:p>
                    <w:p><w:pPr><w:pStyle w:val="SubHeading"/></w:pPr><w:r><w:t>异常处理</w:t></w:r></w:p>
                    <w:p><w:pPr><w:outlineLvl w:val="2"/></w:pPr><w:r><w:t>进账校验</w:t></w:r></w:p>
                    <w:p><w:pPr><w:outlineLvl w:val="9"/></w:pPr><w:r><w:t>正文级别九不作为标题，保留完整章节路径。</w:t></w:r></w:p>
                    <w:p><w:pPr><w:pStyle w:val="CyclicA"/></w:pPr><w:r><w:t>环形继承样式正文不死循环。</w:t></w:r></w:p>
                  </w:body>
                </w:document>
                """.formatted(ns);
        String stylesXml = """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <w:styles xmlns:w="%s">
                  <w:style w:type="paragraph" w:styleId="CustomHeading">
                    <w:name w:val="Equipment Heading"/>
                    <w:pPr><w:outlineLvl w:val="0"/></w:pPr>
                  </w:style>
                  <w:style w:type="paragraph" w:styleId="BaseSub">
                    <w:pPr><w:outlineLvl w:val="1"/></w:pPr>
                  </w:style>
                  <w:style w:type="paragraph" w:styleId="SubHeading">
                    <w:basedOn w:val="BaseSub"/>
                  </w:style>
                  <w:style w:type="paragraph" w:styleId="TOC10">
                    <w:pPr><w:outlineLvl w:val="9"/></w:pPr>
                  </w:style>
                  <w:style w:type="paragraph" w:styleId="CyclicA">
                    <w:basedOn w:val="CyclicB"/>
                  </w:style>
                  <w:style w:type="paragraph" w:styleId="CyclicB">
                    <w:basedOn w:val="CyclicA"/>
                  </w:style>
                </w:styles>
                """.formatted(ns);
        try (OutputStream out = Files.newOutputStream(docx); ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("word/document.xml"));
            zip.write(docXml.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("word/styles.xml"));
            zip.write(stylesXml.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }

        DocxBlockParser.ParsedDocx parsed = DocxBlockParser.parse(docx);

        assertThat(parsed.blocks()).anySatisfy(block -> {
            assertThat(block.content()).contains("正文级别九不作为标题");
            assertThat(block.headingPath()).containsExactly("Equipment", "异常处理", "进账校验");
        });
        assertThat(parsed.blocks()).anySatisfy(block -> {
            assertThat(block.content()).contains("环形继承样式正文不死循环");
            assertThat(block.headingPath()).containsExactly("Equipment", "异常处理", "进账校验");
        });
        assertThat(parsed.blocks()).noneMatch(block -> block.headingPath().contains("目录条目不应成标题"));
    }

    @Test
    void doesNotExcludeCustomHeadingsContainingTocSubstringWhileStillIgnoringActualTocStyles() throws Exception {
        Path docx = tempDir.resolve("stock-heading.docx");
        String ns = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";
        String docXml = """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <w:document xmlns:w="%s">
                  <w:body>
                    <w:p><w:pPr><w:pStyle w:val="TOC1"/></w:pPr><w:r><w:t>目录一级条目</w:t></w:r></w:p>
                    <w:p><w:pPr><w:pStyle w:val="TOC Heading"/></w:pPr><w:r><w:t>目录标题</w:t></w:r></w:p>
                    <w:p><w:pPr><w:pStyle w:val="StockHeading"/></w:pPr><w:r><w:t>Stock</w:t></w:r></w:p>
                    <w:p><w:r><w:t>Stock body.</w:t></w:r></w:p>
                    <w:p><w:pPr><w:pStyle w:val="ProtocolHeading"/></w:pPr><w:r><w:t>Protocol</w:t></w:r></w:p>
                    <w:p><w:r><w:t>Protocol body.</w:t></w:r></w:p>
                  </w:body>
                </w:document>
                """.formatted(ns);
        String stylesXml = """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <w:styles xmlns:w="%s">
                  <w:style w:type="paragraph" w:styleId="TOC1"><w:pPr><w:outlineLvl w:val="0"/></w:pPr></w:style>
                  <w:style w:type="paragraph" w:styleId="TOC Heading"><w:pPr><w:outlineLvl w:val="0"/></w:pPr></w:style>
                  <w:style w:type="paragraph" w:styleId="StockHeading"><w:pPr><w:outlineLvl w:val="0"/></w:pPr></w:style>
                  <w:style w:type="paragraph" w:styleId="ProtocolHeading"><w:pPr><w:outlineLvl w:val="1"/></w:pPr></w:style>
                </w:styles>
                """
            .formatted(ns);
        try (OutputStream out = Files.newOutputStream(docx); ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("word/document.xml"));
            zip.write(docXml.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("word/styles.xml"));
            zip.write(stylesXml.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }

        DocxBlockParser.ParsedDocx parsed = DocxBlockParser.parse(docx);

        assertThat(parsed.blocks()).hasSize(4);
        assertThat(parsed.blocks().get(0).headingPath()).isEmpty();
        assertThat(parsed.blocks().get(1).headingPath()).isEmpty();
        assertThat(parsed.blocks().get(2).content()).isEqualTo("Stock body.");
        assertThat(parsed.blocks().get(2).headingPath()).containsExactly("Stock");
        assertThat(parsed.blocks().get(3).content()).isEqualTo("Protocol body.");
        assertThat(parsed.blocks().get(3).headingPath()).containsExactly("Stock", "Protocol");
    }

    @Test
    void popsSiblingAndDeeperHeadingsByActualLevelAcrossSkippedLevelsAndBacktracks() throws Exception {
        Path docx = tempDir.resolve("skipped-levels.docx");
        String ns = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";
        String docXml = """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <w:document xmlns:w="%s">
                  <w:body>
                    <w:p><w:pPr><w:outlineLvl w:val="0"/></w:pPr><w:r><w:t>Root</w:t></w:r></w:p>
                    <w:p><w:pPr><w:outlineLvl w:val="2"/></w:pPr><w:r><w:t>ChildA</w:t></w:r></w:p>
                    <w:p><w:r><w:t>Body A.</w:t></w:r></w:p>
                    <w:p><w:pPr><w:outlineLvl w:val="2"/></w:pPr><w:r><w:t>ChildB</w:t></w:r></w:p>
                    <w:p><w:r><w:t>Body B.</w:t></w:r></w:p>
                    <w:p><w:pPr><w:outlineLvl w:val="1"/></w:pPr><w:r><w:t>Mid</w:t></w:r></w:p>
                    <w:p><w:r><w:t>Body Mid.</w:t></w:r></w:p>
                    <w:p><w:pPr><w:outlineLvl w:val="0"/></w:pPr><w:r><w:t>NextRoot</w:t></w:r></w:p>
                    <w:p><w:r><w:t>Body Next.</w:t></w:r></w:p>
                  </w:body>
                </w:document>
                """.formatted(ns);
        try (OutputStream out = Files.newOutputStream(docx); ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("word/document.xml"));
            zip.write(docXml.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }

        DocxBlockParser.ParsedDocx parsed = DocxBlockParser.parse(docx);

        assertThat(parsed.blocks()).hasSize(4);
        assertThat(parsed.blocks().get(0).content()).isEqualTo("Body A.");
        assertThat(parsed.blocks().get(0).headingPath()).containsExactly("Root", "ChildA");
        assertThat(parsed.blocks().get(1).content()).isEqualTo("Body B.");
        assertThat(parsed.blocks().get(1).headingPath()).containsExactly("Root", "ChildB");
        assertThat(parsed.blocks().get(2).content()).isEqualTo("Body Mid.");
        assertThat(parsed.blocks().get(2).headingPath()).containsExactly("Root", "Mid");
        assertThat(parsed.blocks().get(3).content()).isEqualTo("Body Next.");
        assertThat(parsed.blocks().get(3).headingPath()).containsExactly("NextRoot");
    }

    static Path writeSyntheticSddDocx(Path target) throws IOException {
        String xml = """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                  <w:body>
                    <w:p><w:pPr><w:pStyle w:val="1"/></w:pPr><w:r><w:t>简介</w:t></w:r></w:p>
                    <w:tbl>
                      <w:tr><w:tc><w:p/></w:tc><w:tc><w:p/></w:tc></w:tr>
                    </w:tbl>
                    <w:p><w:pPr><w:pStyle w:val="2"/></w:pPr><w:r><w:t>定义、首字母缩写词和缩略语</w:t></w:r></w:p>
                    <w:tbl>
                      <w:tr>
                        <w:tc><w:p><w:r><w:t>术语、缩写</w:t></w:r></w:p></w:tc>
                        <w:tc><w:p><w:r><w:t>释义</w:t></w:r></w:p></w:tc>
                      </w:tr>
                      <w:tr>
                        <w:tc><w:p><w:r><w:t>EQP</w:t></w:r></w:p></w:tc>
                        <w:tc><w:p><w:r><w:t>机台设备</w:t></w:r></w:p></w:tc>
                      </w:tr>
                      <w:tr>
                        <w:tc><w:p><w:r><w:t>EDC</w:t></w:r></w:p></w:tc>
                        <w:tc><w:p><w:r><w:t>工程数据采集</w:t></w:r></w:p></w:tc>
                      </w:tr>
                    </w:tbl>
                    <w:p><w:pPr><w:pStyle w:val="1"/></w:pPr><w:r><w:t>Equipment</w:t></w:r></w:p>
                    <w:p><w:pPr><w:pStyle w:val="2"/></w:pPr><w:r><w:t>异常处理</w:t></w:r></w:p>
                    <w:p><w:r><w:t>机台状态异常时禁止进账，并记录错误码 EQP-ERR-01。</w:t></w:r></w:p>
                    <w:p><w:pPr><w:pStyle w:val="2"/></w:pPr><w:r><w:t>对象属性定义</w:t></w:r></w:p>
                    <w:tbl>
                      <w:tr>
                        <w:tc><w:p><w:r><w:t>Mode</w:t></w:r></w:p></w:tc>
                        <w:tc><w:p><w:r><w:t>Field</w:t></w:r></w:p></w:tc>
                        <w:tc><w:p><w:r><w:t>Desc</w:t></w:r></w:p></w:tc>
                      </w:tr>
                      <w:tr>
                        <w:tc><w:tcPr><w:vMerge w:val="restart"/></w:tcPr><w:p><w:r><w:t>Auto</w:t></w:r></w:p></w:tc>
                        <w:tc><w:p><w:r><w:t>PortType</w:t></w:r></w:p></w:tc>
                        <w:tc><w:p><w:r><w:t>端口类型</w:t></w:r></w:p></w:tc>
                      </w:tr>
                      <w:tr>
                        <w:tc><w:tcPr><w:vMerge/></w:tcPr><w:p/></w:tc>
                        <w:tc><w:p><w:r><w:t>LoadMode</w:t></w:r></w:p></w:tc>
                        <w:tc><w:p><w:r><w:t>上料模式</w:t></w:r></w:p></w:tc>
                      </w:tr>
                      <w:tr>
                        <w:tc><w:p><w:r><w:t>Manual</w:t></w:r></w:p></w:tc>
                        <w:tc><w:tcPr><w:gridSpan w:val="2"/></w:tcPr><w:p><w:r><w:t>人工模式说明字段</w:t></w:r></w:p></w:tc>
                      </w:tr>
                      <w:tr>
                        <w:tc><w:p><w:r><w:t>Semi</w:t></w:r></w:p></w:tc>
                        <w:tc><w:p><w:r><w:t>AccessMode</w:t></w:r></w:p></w:tc>
                        <w:tc><w:p><w:r><w:t>访问模式说明与上料权限</w:t></w:r></w:p></w:tc>
                      </w:tr>
                    </w:tbl>
                    <w:p><w:pPr><w:pStyle w:val="1"/></w:pPr><w:r><w:t>Capability</w:t></w:r></w:p>
                    <w:p><w:pPr><w:pStyle w:val="2"/></w:pPr><w:r><w:t>异常处理</w:t></w:r></w:p>
                    <w:p><w:r><w:t>能力组为空时拒绝绑定，返回 CAP-ERR-02。</w:t></w:r></w:p>
                  </w:body>
                </w:document>
                """;
        try (OutputStream out = Files.newOutputStream(target); ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("word/document.xml"));
            zip.write(xml.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("word/media/image1.png"));
            zip.write(new byte[] { 1, 2, 3 });
            zip.closeEntry();
        }
        return target;
    }

}
