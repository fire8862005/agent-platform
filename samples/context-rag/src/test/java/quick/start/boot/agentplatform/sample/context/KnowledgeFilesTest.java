package quick.start.boot.agentplatform.sample.context;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class KnowledgeFilesTest {

    @TempDir
    Path directory;

    @Test
    void policyKeepsTheRuleAndItsExceptionTogether() throws Exception {
        Path file = Files.writeString(directory.resolve("policy.txt"),
                "Refund window\nReturn within 30 days.\nException: final sale.\n\nPayment\nRefund to the original card.");
        assertThat(KnowledgeFiles.read(file, KnowledgeFiles.Kind.POLICY)).containsExactly(
                "Refund window\nReturn within 30 days.\nException: final sale.",
                "Payment\nRefund to the original card.");
    }

    @Test
    void windowsLineEndingsDoNotSplitEveryLineIntoASeparateChunk() throws Exception {
        Path file = Files.writeString(directory.resolve("windows.txt"),
                "Rule\r\nRefund.\r\nException.\r\n\r\nPayment.");
        assertThat(KnowledgeFiles.read(file, KnowledgeFiles.Kind.POLICY)).containsExactly("Rule\nRefund.\nException.",
                "Payment.");
    }

    @Test
    void faqKeepsEachQuestionAndAnswerTogether() throws Exception {
        Path file = Files.writeString(directory.resolve("faq.txt"), "When?\tTomorrow.\nWhere?\tTo the original card.");
        assertThat(KnowledgeFiles.read(file, KnowledgeFiles.Kind.FAQ)).containsExactly("When?\nTomorrow.",
                "Where?\nTo the original card.");
    }

    @Test
    void splitsLongPlainTextButDoesNotSilentlyCutAnOversizeRule() throws Exception {
        var text = "Keep the same scope for every lookup. ".repeat(200) + "End marker.";
        Path file = Files.writeString(directory.resolve("long.txt"), text);
        var chunks = KnowledgeFiles.read(file, KnowledgeFiles.Kind.TEXT);
        assertThat(chunks).hasSizeGreaterThan(1);
        assertThat(chunks.getLast()).contains("End marker.");
        assertThatThrownBy(() -> KnowledgeFiles.read(file, KnowledgeFiles.Kind.POLICY))
            .hasMessageContaining("semantic boundary");
    }

    @Test
    void rejectsMalformedFaqAndEmptyPolicy() throws Exception {
        Path file = Files.writeString(directory.resolve("invalid.txt"), "No answer");
        assertThatThrownBy(() -> KnowledgeFiles.read(file, KnowledgeFiles.Kind.FAQ))
            .isInstanceOf(IllegalArgumentException.class);
        Files.writeString(file, "\n\n");
        assertThatThrownBy(() -> KnowledgeFiles.read(file, KnowledgeFiles.Kind.POLICY))
            .isInstanceOf(IllegalArgumentException.class);
    }

}
