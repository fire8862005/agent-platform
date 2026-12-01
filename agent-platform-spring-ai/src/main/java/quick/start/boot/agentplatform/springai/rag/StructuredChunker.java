package quick.start.boot.agentplatform.springai.rag;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.ai.document.Document;
import org.springframework.ai.tokenizer.JTokkitTokenCountEstimator;
import org.springframework.ai.tokenizer.TokenCountEstimator;

/**
 * 结构感知文档分块器，面向企业知识库入库前的分块治理。
 * <p>
 * 解决传统定长切分的三类典型线上问题：
 * <ul>
 * <li>为每个切片自动补全章节路径前缀（{@code headingPath}），消除脱离上下文的孤立切片；</li>
 * <li>保护表格（切分时重复表头）与代码块（优先按行边界切分并保留围栏），避免结构被拦腰截断；</li>
 * <li>支持基于 Token 预算的滑窗重叠与父子分块（小块精准检索、大块完整召回）。</li>
 * </ul>
 */
public final class StructuredChunker {

    public static final int DEFAULT_MAX_TOKENS = 512;

    public static final int DEFAULT_OVERLAP_TOKENS = 64;

    public static final String DEFAULT_HEADING_SEPARATOR = " > ";

    public static final int MIN_MAX_TOKENS = 16;

    private static final Pattern SENTENCE_BOUNDARY = Pattern.compile("(?<=[。！？!?；;\\n])|(?<=\\.)\\s+");

    private static final Pattern MARKDOWN_TABLE_SEPARATOR = Pattern.compile("^\\s*\\|?[\\s:\\-|]+\\|?\\s*$");

    private final TokenCountEstimator tokenEstimator;

    private final int maxTokens;

    private final int overlapTokens;

    private final String headingSeparator;

    private StructuredChunker(Builder builder) {
        this.tokenEstimator = builder.tokenEstimator;
        this.maxTokens = builder.maxTokens;
        this.overlapTokens = builder.overlapTokens;
        this.headingSeparator = builder.headingSeparator;
    }

    public static Builder builder() {
        return new Builder();
    }

    /** 将文档结构块切分为带章节路径与元数据的一级切片。 */
    public List<Chunk> split(String documentId, List<Block> blocks) {
        RagDiagnostics.requireNonBlank(documentId, "documentId");
        Objects.requireNonNull(blocks, "blocks");
        var chunks = new ArrayList<Chunk>();
        int index = 0;
        for (Block block : blocks) {
            if (block == null || block.content().isBlank()) {
                continue;
            }
            for (RenderedPiece piece : splitBlock(block)) {
                chunks.add(buildChunk(documentId + "#" + index, null, index, documentId, block, piece.rendered()));
                index++;
            }
        }
        return List.copyOf(chunks);
    }

    /**
     * 生成父子两级切片：先按当前分块器参数生成大粒度父切片，再按子块预算切分并建立 {@code parentId} 关联。
     */
    public ParentChildResult splitParentChild(String documentId, List<Block> blocks, int childMaxTokens,
            int childOverlapTokens) {
        RagDiagnostics.requireNonBlank(documentId, "documentId");
        Objects.requireNonNull(blocks, "blocks");
        validateBudget(childMaxTokens, childOverlapTokens);
        if (childMaxTokens > this.maxTokens) {
            throw new IllegalArgumentException("childMaxTokens must not exceed parent maxTokens");
        }
        StructuredChunker childChunker = StructuredChunker.builder()
            .tokenEstimator(tokenEstimator)
            .maxTokens(childMaxTokens)
            .overlapTokens(childOverlapTokens)
            .headingSeparator(headingSeparator)
            .build();
        var parents = new ArrayList<Chunk>();
        var children = new ArrayList<Chunk>();
        int parentIndex = 0;
        for (Block block : blocks) {
            if (block == null || block.content().isBlank()) {
                continue;
            }
            for (RenderedPiece parentPiece : splitBlock(block)) {
                String parentId = documentId + "#p" + parentIndex;
                parents.add(buildChunk(parentId, null, parentIndex, documentId, block, parentPiece.rendered()));
                Block childSource = new Block(block.kind(), block.headingPath(), parentPiece.rawBody(),
                        block.metadata());
                int childIndex = 0;
                for (RenderedPiece childPiece : childChunker.splitBlock(childSource)) {
                    String childId = parentId + "#c" + childIndex;
                    children.add(buildChunk(childId, parentId, childIndex, documentId, block, childPiece.rendered()));
                    childIndex++;
                }
                parentIndex++;
            }
        }
        return new ParentChildResult(List.copyOf(parents), List.copyOf(children));
    }

    private List<RenderedPiece> splitBlock(Block block) {
        String prefix = formatHeadingPrefix(block.headingPath());
        int bodyBudget = maxTokens - estimate(prefix);
        if (bodyBudget < 1) {
            throw new IllegalArgumentException("headingPath prefix exceeds maxTokens budget");
        }
        String normalized = normalizeLineEndings(block.content()).trim();
        if (estimate(normalized) <= bodyBudget) {
            return List.of(new RenderedPiece(normalized, prefix + normalized));
        }
        List<String> bodies = switch (block.kind()) {
            case TABLE -> splitTable(normalized, bodyBudget);
            case CODE -> splitCode(normalized, bodyBudget);
            case PARAGRAPH -> splitParagraph(normalized, bodyBudget);
        };
        var pieces = new ArrayList<RenderedPiece>(bodies.size());
        for (String body : bodies) {
            if (!body.isBlank()) {
                pieces.add(new RenderedPiece(body, prefix + body));
            }
        }
        return pieces;
    }

    private List<String> splitTable(String table, int bodyBudget) {
        List<String> lines = splitLines(table);
        if (lines.size() < 2) {
            return splitByLines(lines, bodyBudget);
        }
        boolean hasMarkdownSeparator = isMarkdownSeparatorRow(lines.get(1));
        int headerLineCount = hasMarkdownSeparator ? 2 : 1;
        if (lines.size() <= headerLineCount) {
            return splitByLines(lines, bodyBudget);
        }
        String header = String.join("\n", lines.subList(0, headerLineCount));
        int rowBudget = bodyBudget - estimate(header + "\n");
        if (rowBudget < 1) {
            return splitByLines(lines, bodyBudget);
        }
        List<String> dataRows = lines.subList(headerLineCount, lines.size());
        return packTableRows(header, dataRows, rowBudget);
    }

    private List<String> packTableRows(String header, List<String> rows, int rowBudget) {
        var chunks = new ArrayList<String>();
        var current = new ArrayList<String>();
        for (String row : rows) {
            if (estimate(row) > rowBudget) {
                flushTableChunk(chunks, header, current);
                for (String piece : splitOversizedUnit(row, rowBudget)) {
                    chunks.add(header + "\n" + piece);
                }
                continue;
            }
            if (!current.isEmpty() && estimate(String.join("\n", current) + "\n" + row) > rowBudget) {
                flushTableChunk(chunks, header, current);
            }
            current.add(row);
        }
        flushTableChunk(chunks, header, current);
        return chunks;
    }

    private static void flushTableChunk(List<String> chunks, String header, List<String> current) {
        if (!current.isEmpty()) {
            chunks.add(header + "\n" + String.join("\n", current));
            current.clear();
        }
    }

    private List<String> splitCode(String code, int bodyBudget) {
        List<String> lines = splitLines(code);
        boolean fenced = lines.size() >= 3 && lines.get(0).trim().startsWith("```")
                && lines.get(lines.size() - 1).trim().equals("```");
        if (!fenced) {
            return splitByLines(lines, bodyBudget);
        }
        String openFence = lines.get(0);
        String closeFence = lines.get(lines.size() - 1);
        int innerBudget = bodyBudget - estimate(openFence + "\n\n" + closeFence);
        if (innerBudget < 1) {
            return splitByLines(lines, bodyBudget);
        }
        List<String> innerChunks = splitByLines(lines.subList(1, lines.size() - 1), innerBudget);
        var wrapped = new ArrayList<String>(innerChunks.size());
        for (String inner : innerChunks) {
            wrapped.add(openFence + "\n" + inner + "\n" + closeFence);
        }
        return wrapped;
    }

    private List<String> splitByLines(List<String> lines, int budget) {
        var chunks = new ArrayList<String>();
        var current = new ArrayList<String>();
        for (String line : lines) {
            if (estimate(line) > budget) {
                flushLines(chunks, current);
                chunks.addAll(splitOversizedUnit(line, budget));
                continue;
            }
            if (!current.isEmpty() && estimate(String.join("\n", current) + "\n" + line) > budget) {
                flushLines(chunks, current);
            }
            current.add(line);
        }
        flushLines(chunks, current);
        return chunks;
    }

    private static void flushLines(List<String> chunks, List<String> current) {
        if (!current.isEmpty()) {
            chunks.add(String.join("\n", current));
            current.clear();
        }
    }

    private List<String> splitParagraph(String paragraph, int bodyBudget) {
        List<String> units = splitIntoUnits(paragraph, bodyBudget);
        var chunks = new ArrayList<String>();
        List<String> current = new ArrayList<>();
        for (String unit : units) {
            if (!current.isEmpty() && estimate(joinUnits(current, unit)) > bodyBudget) {
                chunks.add(joinUnits(current));
                current = buildOverlapWindow(current, unit, bodyBudget);
            }
            current.add(unit);
        }
        if (!current.isEmpty()) {
            chunks.add(joinUnits(current));
        }
        return chunks;
    }

    private List<String> buildOverlapWindow(List<String> previous, String nextUnit, int bodyBudget) {
        int maxOverlap = Math.min(overlapTokens, bodyBudget - 1);
        if (maxOverlap <= 0 || previous.size() <= 1) {
            return new ArrayList<>();
        }
        var suffix = new ArrayList<String>();
        // 至少保留一个旧单元不被带入，并确保加上 nextUnit 后仍不超过 bodyBudget，保证严格前向推进
        for (int i = previous.size() - 1; i >= 1; i--) {
            String candidate = previous.get(i);
            suffix.add(0, candidate);
            if (estimate(joinUnits(suffix)) > maxOverlap || estimate(joinUnits(suffix, nextUnit)) > bodyBudget) {
                suffix.remove(0);
                break;
            }
        }
        return suffix;
    }

    private List<String> splitIntoUnits(String text, int budget) {
        var rawSegments = new ArrayList<String>();
        Matcher matcher = SENTENCE_BOUNDARY.matcher(text);
        int start = 0;
        while (matcher.find()) {
            String segment = text.substring(start, matcher.end()).trim();
            if (!segment.isEmpty()) {
                rawSegments.add(segment);
            }
            start = matcher.end();
        }
        if (start < text.length()) {
            String tail = text.substring(start).trim();
            if (!tail.isEmpty()) {
                rawSegments.add(tail);
            }
        }
        var units = new ArrayList<String>(rawSegments.size());
        for (String segment : rawSegments) {
            if (estimate(segment) <= budget) {
                units.add(segment);
            }
            else {
                units.addAll(splitOversizedUnit(segment, budget));
            }
        }
        return units;
    }

    private List<String> splitOversizedUnit(String text, int budget) {
        int[] codePointEnds = codePointEndOffsets(text);
        var parts = new ArrayList<String>();
        int startIndex = 0;
        while (startIndex < codePointEnds.length) {
            int startOffset = startIndex == 0 ? 0 : codePointEnds[startIndex - 1];
            int bestIndex = findMaxFittingCodePointIndex(text, codePointEnds, startIndex, startOffset, budget);
            String piece = text.substring(startOffset, codePointEnds[bestIndex]).trim();
            if (!piece.isEmpty()) {
                parts.add(piece);
            }
            startIndex = skipWhitespaceCodePoints(text, codePointEnds, bestIndex + 1);
        }
        return parts;
    }

    private int findMaxFittingCodePointIndex(String text, int[] codePointEnds, int startIndex, int startOffset,
            int budget) {
        int low = startIndex;
        int high = codePointEnds.length - 1;
        int best = startIndex;
        while (low <= high) {
            int mid = (low + high) >>> 1;
            if (estimate(text.substring(startOffset, codePointEnds[mid])) <= budget) {
                best = mid;
                low = mid + 1;
            }
            else {
                high = mid - 1;
            }
        }
        return best;
    }

    private static int[] codePointEndOffsets(String text) {
        int count = text.codePointCount(0, text.length());
        int[] ends = new int[count];
        int offset = 0;
        for (int i = 0; i < count; i++) {
            offset += Character.charCount(text.codePointAt(offset));
            ends[i] = offset;
        }
        return ends;
    }

    private static int skipWhitespaceCodePoints(String text, int[] codePointEnds, int index) {
        int current = index;
        while (current < codePointEnds.length) {
            int offset = current == 0 ? 0 : codePointEnds[current - 1];
            if (!Character.isWhitespace(text.codePointAt(offset))) {
                break;
            }
            current++;
        }
        return current;
    }

    private String formatHeadingPrefix(List<String> headingPath) {
        if (headingPath.isEmpty()) {
            return "";
        }
        return "[" + String.join(headingSeparator, headingPath) + "]\n";
    }

    private Chunk buildChunk(String id, String parentId, int index, String documentId, Block block, String content) {
        var metadata = new LinkedHashMap<String, Object>(block.metadata());
        metadata.put("documentId", documentId);
        metadata.put("chunkIndex", index);
        metadata.put("blockKind", block.kind().name());
        if (!block.headingPath().isEmpty()) {
            metadata.put("headingPath", String.join(headingSeparator, block.headingPath()));
        }
        if (parentId != null) {
            metadata.put("parentId", parentId);
        }
        return new Chunk(id, parentId, index, block.kind(), block.headingPath(), content, Map.copyOf(metadata));
    }

    private int estimate(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        return tokenEstimator.estimate(text);
    }

    private static String joinUnits(List<String> units) {
        return String.join("\n", units);
    }

    private static String joinUnits(List<String> units, String extra) {
        if (units.isEmpty()) {
            return extra;
        }
        return String.join("\n", units) + "\n" + extra;
    }

    private static String normalizeLineEndings(String text) {
        return text.replace("\r\n", "\n").replace('\r', '\n');
    }

    private static List<String> splitLines(String text) {
        String[] raw = text.split("\n", -1);
        var lines = new ArrayList<String>(raw.length);
        for (String line : raw) {
            lines.add(line);
        }
        return lines;
    }

    private static boolean isMarkdownSeparatorRow(String line) {
        return line.contains("-") && MARKDOWN_TABLE_SEPARATOR.matcher(line).matches();
    }

    private static void validateBudget(int maxTokens, int overlapTokens) {
        if (maxTokens < MIN_MAX_TOKENS) {
            throw new IllegalArgumentException("maxTokens must be at least " + MIN_MAX_TOKENS);
        }
        if (overlapTokens < 0 || overlapTokens >= maxTokens) {
            throw new IllegalArgumentException("overlapTokens must be in [0, maxTokens)");
        }
    }

    private record RenderedPiece(String rawBody, String rendered) {
    }

    public enum BlockKind {

        PARAGRAPH, TABLE, CODE

    }

    public record Block(BlockKind kind, List<String> headingPath, String content, Map<String, Object> metadata) {

        public Block {
            Objects.requireNonNull(kind, "kind");
            headingPath = sanitizeHeadingPath(headingPath);
            content = content == null ? "" : content;
            metadata = metadata == null ? Map.of() : Map.copyOf(metadata);
        }

        public static Block paragraph(List<String> headingPath, String content) {
            return new Block(BlockKind.PARAGRAPH, headingPath, content, Map.of());
        }

        public static Block paragraph(List<String> headingPath, String content, Map<String, Object> metadata) {
            return new Block(BlockKind.PARAGRAPH, headingPath, content, metadata);
        }

        public static Block table(List<String> headingPath, String content) {
            return new Block(BlockKind.TABLE, headingPath, content, Map.of());
        }

        public static Block table(List<String> headingPath, String content, Map<String, Object> metadata) {
            return new Block(BlockKind.TABLE, headingPath, content, metadata);
        }

        public static Block code(List<String> headingPath, String content) {
            return new Block(BlockKind.CODE, headingPath, content, Map.of());
        }

        public static Block code(List<String> headingPath, String content, Map<String, Object> metadata) {
            return new Block(BlockKind.CODE, headingPath, content, metadata);
        }

        private static List<String> sanitizeHeadingPath(List<String> path) {
            if (path == null || path.isEmpty()) {
                return List.of();
            }
            var clean = new ArrayList<String>(path.size());
            for (String segment : path) {
                if (segment != null && !segment.isBlank()) {
                    clean.add(segment.trim());
                }
            }
            return List.copyOf(clean);
        }

    }

    public record Chunk(String id, String parentId, int index, BlockKind kind, List<String> headingPath, String content,
            Map<String, Object> metadata) {

        public Chunk {
            RagDiagnostics.requireNonBlank(id, "id");
            Objects.requireNonNull(kind, "kind");
            headingPath = headingPath == null ? List.of() : List.copyOf(headingPath);
            content = content == null ? "" : content;
            metadata = metadata == null ? Map.of() : Map.copyOf(metadata);
        }

        /** 转换为 Spring AI {@link Document}，可直接写入 {@code VectorStore} 或全文检索索引。 */
        public Document toDocument() {
            return Document.builder().id(id).text(content).metadata(metadata).build();
        }

    }

    public record ParentChildResult(List<Chunk> parents, List<Chunk> children) {

        public ParentChildResult {
            parents = parents == null ? List.of() : List.copyOf(parents);
            children = children == null ? List.of() : List.copyOf(children);
        }

    }

    public static final class Builder {

        private TokenCountEstimator tokenEstimator = new JTokkitTokenCountEstimator();

        private int maxTokens = DEFAULT_MAX_TOKENS;

        private int overlapTokens = DEFAULT_OVERLAP_TOKENS;

        private String headingSeparator = DEFAULT_HEADING_SEPARATOR;

        private Builder() {
        }

        public Builder tokenEstimator(TokenCountEstimator tokenEstimator) {
            this.tokenEstimator = Objects.requireNonNull(tokenEstimator, "tokenEstimator");
            return this;
        }

        public Builder maxTokens(int maxTokens) {
            if (maxTokens < MIN_MAX_TOKENS) {
                throw new IllegalArgumentException("maxTokens must be at least " + MIN_MAX_TOKENS);
            }
            this.maxTokens = maxTokens;
            return this;
        }

        public Builder overlapTokens(int overlapTokens) {
            if (overlapTokens < 0) {
                throw new IllegalArgumentException("overlapTokens must not be negative");
            }
            this.overlapTokens = overlapTokens;
            return this;
        }

        public Builder headingSeparator(String headingSeparator) {
            this.headingSeparator = RagDiagnostics.requireNonBlank(headingSeparator, "headingSeparator");
            return this;
        }

        public StructuredChunker build() {
            validateBudget(maxTokens, overlapTokens);
            return new StructuredChunker(this);
        }

    }

}
