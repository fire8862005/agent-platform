package quick.start.boot.agentplatform.sample.context;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.function.Function;
import org.springframework.ai.document.Document;
import org.springframework.ai.tokenizer.JTokkitTokenCountEstimator;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;

/**
 * 读取本地 UTF-8 资料，并根据资料的业务结构选择分块策略。
 */
final class KnowledgeFiles {

    private static final int MAX_BYTES = 65_536;

    private static final int CHUNK_TOKENS = 256;

    private KnowledgeFiles() {
    }

    static List<String> read(Path file, Kind kind) throws IOException {
        return kind.split.apply(readText(file));
    }

    private static String readText(Path file) throws IOException {
        try (var input = Files.newInputStream(file)) {
            byte[] bytes = input.readNBytes(MAX_BYTES + 1);
            if (bytes.length > MAX_BYTES) {
                throw new IllegalArgumentException("knowledge file exceeds 64 KiB");
            }
            String text = StandardCharsets.UTF_8.newDecoder()
                .decode(ByteBuffer.wrap(bytes))
                .toString()
                .replace("\r\n", "\n")
                .replace('\r', '\n')
                .strip();
            if (text.isBlank()) {
                throw new IllegalArgumentException("knowledge file is empty");
            }
            return text;
        }
    }

    private static List<String> policy(String text) {
        return Arrays.stream(text.split("\\R\\h*\\R(?:\\h*\\R)*"))
            .map(String::strip)
            .map(KnowledgeFiles::checkUnit)
            .toList();
    }

    private static List<String> faq(String text) {
        return text.lines().filter(line -> !line.isBlank()).map(KnowledgeFiles::faqPair).toList();
    }

    private static List<String> plainText(String text) {
        return TokenTextSplitter.builder()
            .withChunkSize(CHUNK_TOKENS)
            .withMinChunkSizeChars(40)
            .withMinChunkLengthToEmbed(1)
            .withMaxNumChunks(MAX_BYTES)
            .withPunctuationMarks(List.of('.', '?', '!', '\n', '\u3002', '\uff1f', '\uff01'))
            .build()
            .apply(List.of(new Document(text)))
            .stream()
            .map(Document::getText)
            .toList();
    }

    private static String faqPair(String line) {
        String[] pair = line.split("\\t", 2);
        if (pair.length != 2 || pair[0].isBlank() || pair[1].isBlank()) {
            throw new IllegalArgumentException("FAQ requires a question and answer separated by a tab");
        }
        return checkUnit(pair[0].strip() + "\n" + pair[1].strip());
    }

    private static String checkUnit(String text) {
        if (new JTokkitTokenCountEstimator().estimate(text) > CHUNK_TOKENS) {
            throw new IllegalArgumentException(
                    "knowledge section exceeds 256 estimated tokens; split it at a semantic boundary");
        }
        return text;
    }

    enum Kind {

        POLICY(KnowledgeFiles::policy), FAQ(KnowledgeFiles::faq), TEXT(KnowledgeFiles::plainText);

        private final Function<String, List<String>> split;

        Kind(Function<String, List<String>> split) {
            this.split = split;
        }

    }

}
