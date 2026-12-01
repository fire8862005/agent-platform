package quick.start.boot.mdsassistant;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;
import quick.start.boot.agentplatform.springai.rag.StructuredChunker;

/**
 * 面向 OOXML（{@code .docx}）的轻量结构解析器。
 * <p>
 * 仅依赖 JDK 标准库解析 {@code word/document.xml}：还原多级章节路径（{@code headingPath}）、过滤空占位表、
 * 展开行列合并单元格为 Markdown 表格，并输出可直接交由 {@link StructuredChunker} 分块的
 * {@link StructuredChunker.Block}。 图片与页眉页脚不参与文本提取，并在 {@link Stats} 中显式记录覆盖边界。
 */
final class DocxBlockParser {

    private static final String WORD_NS = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";

    private static final Pattern HEADING_STYLE = Pattern.compile("^(?:heading\\s*|标题\\s*)?([1-9])$",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern TOC_STYLE = Pattern
        .compile("^(?:toc(?:\\s*\\d+|\\s*heading)?|目录(?:\\s*\\d+|\\s*标题)?)$", Pattern.CASE_INSENSITIVE);

    private static final int UNSET_OUTLINE = -1;

    private static final int BODY_OUTLINE_LEVEL = 9;

    private DocxBlockParser() {
    }

    static ParsedDocx parse(Path docxPath) throws IOException {
        Objects.requireNonNull(docxPath, "docxPath");
        try (ZipFile zip = new ZipFile(docxPath.toFile())) {
            ZipEntry docEntry = zip.getEntry("word/document.xml");
            if (docEntry == null) {
                throw new IOException("missing word/document.xml in docx: " + docxPath.getFileName());
            }
            int imageCount = countMediaEntries(zip);
            Map<String, Integer> styleOutlineLevels = readStyleOutlineLevels(zip);
            Document xml = parseXml(zip.getInputStream(docEntry));
            return extractBlocks(xml, styleOutlineLevels, imageCount);
        }
    }

    private static int countMediaEntries(ZipFile zip) {
        int count = 0;
        var entries = zip.entries();
        while (entries.hasMoreElements()) {
            ZipEntry entry = entries.nextElement();
            if (!entry.isDirectory() && entry.getName().startsWith("word/media/")) {
                count++;
            }
        }
        return count;
    }

    private static Document parseXml(InputStream stream) throws IOException {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setExpandEntityReferences(false);
            return factory.newDocumentBuilder().parse(stream);
        }
        catch (ParserConfigurationException | SAXException error) {
            throw new IOException("failed to parse word/document.xml", error);
        }
    }

    private static ParsedDocx extractBlocks(Document xml, Map<String, Integer> styleOutlineLevels, int imageCount) {
        NodeList bodies = xml.getElementsByTagNameNS(WORD_NS, "body");
        if (bodies.getLength() == 0) {
            return new ParsedDocx(List.of(), List.of(), new Stats(0, 0, 0, imageCount));
        }
        Node body = bodies.item(0);
        var headingStack = new ArrayList<HeadingEntry>();
        var blocks = new ArrayList<StructuredChunker.Block>();
        var glossary = new ArrayList<GlossaryEntry>();
        int paragraphCount = 0;
        int tableCount = 0;
        int skippedEmptyTables = 0;
        NodeList children = body.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node child = children.item(i);
            if (!(child instanceof Element element)) {
                continue;
            }
            if ("p".equals(element.getLocalName())) {
                paragraphCount += handleParagraph(element, styleOutlineLevels, headingStack, blocks);
            }
            else if ("tbl".equals(element.getLocalName())) {
                boolean added = handleTable(element, headingStack, blocks, glossary);
                if (added) {
                    tableCount++;
                }
                else {
                    skippedEmptyTables++;
                }
            }
        }
        return new ParsedDocx(List.copyOf(blocks), List.copyOf(glossary),
                new Stats(paragraphCount, tableCount, skippedEmptyTables, imageCount));
    }

    private static int handleParagraph(Element paragraph, Map<String, Integer> styleOutlineLevels,
            List<HeadingEntry> headingStack, List<StructuredChunker.Block> blocks) {
        String text = normalizeText(extractText(paragraph));
        if (text.isBlank()) {
            return 0;
        }
        int headingLevel = resolveHeadingLevel(paragraph, styleOutlineLevels);
        if (headingLevel > 0) {
            updateHeadingStack(headingStack, headingLevel, text);
            return 0;
        }
        blocks.add(StructuredChunker.Block.paragraph(currentHeadingPath(headingStack), text));
        return 1;
    }

    private static boolean handleTable(Element table, List<HeadingEntry> headingStack,
            List<StructuredChunker.Block> blocks, List<GlossaryEntry> glossary) {
        List<List<String>> rows = extractTableRows(table);
        if (rows.isEmpty()) {
            return false;
        }
        collectGlossaryEntries(rows, glossary);
        String markdown = renderMarkdownTable(rows);
        blocks.add(StructuredChunker.Block.table(currentHeadingPath(headingStack), markdown));
        return true;
    }

    private static List<List<String>> extractTableRows(Element table) {
        List<Element> rowElements = directChildren(table, "tr");
        var expandedRows = new ArrayList<List<String>>();
        List<String> previousRow = List.of();
        int maxCols = 0;
        for (Element rowElement : rowElements) {
            List<String> row = expandRowCells(rowElement, previousRow);
            if (row.stream().allMatch(String::isBlank)) {
                continue;
            }
            maxCols = Math.max(maxCols, row.size());
            expandedRows.add(row);
            previousRow = row;
        }
        if (expandedRows.isEmpty() || maxCols == 0) {
            return List.of();
        }
        return normalizeColumnWidths(expandedRows, maxCols);
    }

    private static List<String> expandRowCells(Element rowElement, List<String> previousRow) {
        var row = new ArrayList<String>();
        for (Element cell : directChildren(rowElement, "tc")) {
            int span = gridSpan(cell);
            String cellText = resolveMergedText(cell, row.size(), previousRow);
            for (int c = 0; c < span; c++) {
                row.add(cellText);
            }
        }
        return row;
    }

    private static String resolveMergedText(Element cell, int colIndex, List<String> previousRow) {
        String text = escapeTableCell(normalizeText(extractCellText(cell)));
        if (isVerticalMergeContinuation(cell) && text.isEmpty() && colIndex < previousRow.size()) {
            return previousRow.get(colIndex);
        }
        return text;
    }

    private static List<List<String>> normalizeColumnWidths(List<List<String>> rows, int maxCols) {
        var normalized = new ArrayList<List<String>>(rows.size());
        for (List<String> row : rows) {
            if (row.size() == maxCols) {
                normalized.add(List.copyOf(row));
                continue;
            }
            var padded = new ArrayList<String>(maxCols);
            padded.addAll(row);
            while (padded.size() < maxCols) {
                padded.add("");
            }
            normalized.add(List.copyOf(padded));
        }
        return normalized;
    }

    private static void collectGlossaryEntries(List<List<String>> rows, List<GlossaryEntry> glossary) {
        if (rows.size() < 2 || !isGlossaryHeader(rows.getFirst())) {
            return;
        }
        for (int i = 1; i < rows.size(); i++) {
            addGlossaryRow(rows.get(i), glossary);
        }
    }

    private static boolean isGlossaryHeader(List<String> header) {
        return header.size() >= 2 && isTermColumn(header.get(0)) && isDefinitionColumn(header.get(1));
    }

    private static boolean isTermColumn(String header) {
        return header.contains("术语") || header.contains("缩写") || header.toLowerCase(Locale.ROOT).contains("term");
    }

    private static boolean isDefinitionColumn(String header) {
        return header.contains("释义") || header.contains("定义") || header.contains("说明")
                || header.toLowerCase(Locale.ROOT).contains("desc");
    }

    private static void addGlossaryRow(List<String> row, List<GlossaryEntry> glossary) {
        String term = row.get(0).strip();
        String definition = row.get(1).strip();
        if (!term.isBlank() && !definition.isBlank()) {
            glossary.add(new GlossaryEntry(term, definition));
        }
    }

    private static String renderMarkdownTable(List<List<String>> rows) {
        int cols = rows.getFirst().size();
        var sb = new StringBuilder();
        sb.append(formatMarkdownRow(rows.getFirst())).append('\n');
        sb.append('|');
        for (int c = 0; c < cols; c++) {
            sb.append(" --- |");
        }
        for (int r = 1; r < rows.size(); r++) {
            sb.append('\n').append(formatMarkdownRow(rows.get(r)));
        }
        return sb.toString();
    }

    private static String formatMarkdownRow(List<String> cells) {
        var sb = new StringBuilder("|");
        for (String cell : cells) {
            sb.append(' ').append(cell).append(" |");
        }
        return sb.toString();
    }

    private static Map<String, Integer> readStyleOutlineLevels(ZipFile zip) throws IOException {
        ZipEntry stylesEntry = zip.getEntry("word/styles.xml");
        if (stylesEntry == null) {
            return Map.of();
        }
        Document stylesXml = parseXml(zip.getInputStream(stylesEntry));
        var definitions = new HashMap<String, StyleDef>();
        NodeList nodes = stylesXml.getElementsByTagNameNS(WORD_NS, "style");
        for (int i = 0; i < nodes.getLength(); i++) {
            if (nodes.item(i) instanceof Element style) {
                registerStyleDef(style, definitions);
            }
        }
        var resolved = new HashMap<String, Integer>();
        for (String styleId : definitions.keySet()) {
            int level = resolveStyleOutline(styleId, definitions, new HashSet<>());
            if (level >= 0) {
                resolved.put(styleId, level);
            }
        }
        return resolved;
    }

    private static void registerStyleDef(Element style, Map<String, StyleDef> definitions) {
        String id = style.getAttributeNS(WORD_NS, "styleId");
        if (id == null || id.isBlank()) {
            return;
        }
        Element basedOnEl = firstDirectChild(style, "basedOn");
        String basedOn = basedOnEl == null ? "" : basedOnEl.getAttributeNS(WORD_NS, "val");
        int outline = readOutlineLevel(firstDirectChild(style, "pPr"));
        definitions.put(id, new StyleDef(basedOn, outline));
    }

    private static int resolveStyleOutline(String styleId, Map<String, StyleDef> definitions, Set<String> visited) {
        if (styleId == null || styleId.isBlank() || isTocStyle(styleId) || !visited.add(styleId)) {
            return UNSET_OUTLINE;
        }
        StyleDef def = definitions.get(styleId);
        if (def == null) {
            return UNSET_OUTLINE;
        }
        if (def.outlineLevel() != UNSET_OUTLINE) {
            return def.outlineLevel();
        }
        return resolveStyleOutline(def.basedOn(), definitions, visited);
    }

    private static int resolveHeadingLevel(Element paragraph, Map<String, Integer> styleOutlineLevels) {
        Element pPr = firstDirectChild(paragraph, "pPr");
        String style = paragraphStyle(pPr);
        if (isTocStyle(style)) {
            return 0;
        }
        int directOutline = readOutlineLevel(pPr);
        if (directOutline != UNSET_OUTLINE) {
            return toHeadingLevel(directOutline);
        }
        Integer styleOutline = style.isBlank() ? null : styleOutlineLevels.get(style);
        if (styleOutline != null) {
            return toHeadingLevel(styleOutline);
        }
        return headingLevelByName(style);
    }

    private static int readOutlineLevel(Element pPr) {
        if (pPr == null) {
            return UNSET_OUTLINE;
        }
        Element outlineEl = firstDirectChild(pPr, "outlineLvl");
        if (outlineEl == null) {
            return UNSET_OUTLINE;
        }
        String raw = outlineEl.getAttributeNS(WORD_NS, "val");
        try {
            return Integer.parseInt(raw.strip());
        }
        catch (NumberFormatException ignored) {
            return UNSET_OUTLINE;
        }
    }

    private static int toHeadingLevel(int outlineLevel) {
        // OOXML 规范：0..8 对应 1..9 级标题，9 表示正文（body text）。
        return (outlineLevel >= 0 && outlineLevel < BODY_OUTLINE_LEVEL) ? outlineLevel + 1 : 0;
    }

    private static String paragraphStyle(Element pPr) {
        if (pPr == null) {
            return "";
        }
        Element pStyle = firstDirectChild(pPr, "pStyle");
        return pStyle == null ? "" : pStyle.getAttributeNS(WORD_NS, "val");
    }

    private static boolean isTocStyle(String style) {
        return style != null && TOC_STYLE.matcher(style.strip()).matches();
    }

    private static int headingLevelByName(String style) {
        if (style == null || style.isBlank() || isTocStyle(style)) {
            return 0;
        }
        Matcher matcher = HEADING_STYLE.matcher(style.strip());
        return matcher.matches() ? Integer.parseInt(matcher.group(1)) : 0;
    }

    private record StyleDef(String basedOn, int outlineLevel) {
    }

    private record HeadingEntry(int level, String title) {
    }

    private static void updateHeadingStack(List<HeadingEntry> stack, int level, String title) {
        while (!stack.isEmpty() && stack.getLast().level() >= level) {
            stack.removeLast();
        }
        stack.add(new HeadingEntry(level, title));
    }

    private static List<String> currentHeadingPath(List<HeadingEntry> stack) {
        return stack.stream().map(HeadingEntry::title).toList();
    }

    private static int gridSpan(Element cell) {
        Element tcPr = firstDirectChild(cell, "tcPr");
        if (tcPr == null) {
            return 1;
        }
        Element span = firstDirectChild(tcPr, "gridSpan");
        if (span == null) {
            return 1;
        }
        String raw = span.getAttributeNS(WORD_NS, "val");
        try {
            int parsed = Integer.parseInt(raw.strip());
            return Math.max(1, Math.min(parsed, 64));
        }
        catch (NumberFormatException ignored) {
            return 1;
        }
    }

    private static boolean isVerticalMergeContinuation(Element cell) {
        Element tcPr = firstDirectChild(cell, "tcPr");
        if (tcPr == null) {
            return false;
        }
        Element vMerge = firstDirectChild(tcPr, "vMerge");
        if (vMerge == null) {
            return false;
        }
        String val = vMerge.getAttributeNS(WORD_NS, "val");
        return !"restart".equalsIgnoreCase(val);
    }

    private static String extractCellText(Element cell) {
        List<Element> paragraphs = directChildren(cell, "p");
        if (paragraphs.isEmpty()) {
            return extractText(cell);
        }
        var parts = new ArrayList<String>(paragraphs.size());
        for (Element p : paragraphs) {
            String text = normalizeText(extractText(p));
            if (!text.isBlank()) {
                parts.add(text);
            }
        }
        return String.join(" ", parts);
    }

    private static String extractText(Element element) {
        NodeList textNodes = element.getElementsByTagNameNS(WORD_NS, "t");
        var sb = new StringBuilder();
        for (int i = 0; i < textNodes.getLength(); i++) {
            String content = textNodes.item(i).getTextContent();
            if (content != null) {
                sb.append(content);
            }
        }
        return sb.toString();
    }

    private static List<Element> directChildren(Element parent, String localName) {
        var result = new ArrayList<Element>();
        NodeList nodes = parent.getChildNodes();
        for (int i = 0; i < nodes.getLength(); i++) {
            Node node = nodes.item(i);
            if (node instanceof Element el && localName.equals(el.getLocalName())) {
                result.add(el);
            }
        }
        return result;
    }

    private static Element firstDirectChild(Element parent, String localName) {
        NodeList nodes = parent.getChildNodes();
        for (int i = 0; i < nodes.getLength(); i++) {
            Node node = nodes.item(i);
            if (node instanceof Element el && localName.equals(el.getLocalName())) {
                return el;
            }
        }
        return null;
    }

    private static String normalizeText(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.replace('\u00A0', ' ').replaceAll("\\s+", " ").strip();
    }

    private static String escapeTableCell(String value) {
        return value.replace("|", "\\|");
    }

    record ParsedDocx(List<StructuredChunker.Block> blocks, List<GlossaryEntry> glossary, Stats stats) {
    }

    record GlossaryEntry(String term, String definition) {
    }

    record Stats(int paragraphCount, int tableCount, int skippedEmptyTables, int imageCount) {
    }

}
