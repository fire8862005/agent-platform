package quick.start.boot.agentplatform.springai.rag;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.Query;
import quick.start.boot.agentplatform.core.EvidenceRecord;
import quick.start.boot.agentplatform.core.RetrievalSource;
import quick.start.boot.agentplatform.springai.AgentClient;
import quick.start.boot.agentplatform.springai.AgentRequestContext;
import quick.start.boot.agentplatform.springai.AgentRequestExecutor;
import quick.start.boot.agentplatform.springai.AnswerEvidenceStatus;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class CitedQueryAugmenterTest {

    @Test
    void injectsNumberedReferencesAndRecordsCitationIndexInEvidenceTrace() {
        var doc1 = Document.builder()
            .id("c1")
            .text("年假需提前 3 个工作日申请。")
            .metadata(Map.of("source", "员工手册.pdf", "heading_path", "假期管理 > 年假"))
            .score(0.91)
            .build();
        var doc2 = Document.builder()
            .id("c2")
            .text("调休需提前 2 个工作日申请。")
            .metadata(Map.of("source", "考勤管理办法.docx"))
            .score(0.84)
            .build();

        var augmenter = CitedQueryAugmenter.builder()
            .sourceMapper(doc -> new RetrievalSource("hybrid", String.valueOf(doc.getMetadata().get("source")),
                    doc.getId(), doc.getId(), "hr-kb", doc.getScore(), Map.of(), EvidenceRecord.Status.SUCCEEDED,
                    Instant.parse("2026-11-29T00:00:00Z"), 5L))
            .build();

        var timeout = Duration.ofSeconds(5);
        var properties = new AgentProperties(2000, 32000, "", timeout, timeout, timeout);
        var executor = new AgentRequestExecutor(ignored -> List.of(), new ObjectMapper(), properties,
                ObservationRegistry.NOOP);

        var evidence = executor.call(execution -> {
            var query = Query.builder()
                .text("调休需要提前几天？")
                .context(Map.of(AgentRequestContext.ADVISOR_CONTEXT_KEY, execution))
                .build();
            Query augmented = augmenter.augment(query, List.of(doc1, doc2));
            assertThat(augmented.text()).contains("[1] 来源：员工手册.pdf / 假期管理 > 年假")
                .contains("年假需提前 3 个工作日申请。")
                .contains("[2] 来源：考勤管理办法.docx")
                .contains("调休需要提前几天？");
            return execution.evidence();
        });

        assertThat(evidence).hasSize(2);
        assertThat(((RetrievalSource) evidence.get(0)).metadata())
            .containsEntry(CitedQueryAugmenter.CITATION_INDEX_METADATA_KEY, 1);
        assertThat(((RetrievalSource) evidence.get(1)).metadata())
            .containsEntry(CitedQueryAugmenter.CITATION_INDEX_METADATA_KEY, 2);
    }

    @Test
    void extractsCitedSourcesFromAgentClientAnswerInCitationOrderAndVerifies() {
        var unnumbered = new RetrievalSource("manual-tool", "未编号手册", "doc-0", "c0", "kb", 0.5, Map.of(),
                EvidenceRecord.Status.SUCCEEDED, Instant.parse("2026-11-29T00:00:00Z"), 2L);
        var cited2 = new RetrievalSource("hybrid", "考勤制度", "doc-2", "c2", "kb", 0.84,
                Map.of(CitedQueryAugmenter.CITATION_INDEX_METADATA_KEY, 2), EvidenceRecord.Status.SUCCEEDED,
                Instant.parse("2026-11-29T00:00:00Z"), 5L);
        var cited1 = new RetrievalSource("hybrid", "年假制度", "doc-1", "c1", "kb", 0.91,
                Map.of(CitedQueryAugmenter.CITATION_INDEX_METADATA_KEY, 1), EvidenceRecord.Status.SUCCEEDED,
                Instant.parse("2026-11-29T00:00:00Z"), 5L);

        var answer = new AgentClient.Answer("调休需提前 2 个工作日申请[2]，年假需提前 3 个工作日[1]。",
                AnswerEvidenceStatus.RETRIEVAL_SOURCE_AVAILABLE, null, List.of(unnumbered, cited2, cited1), "exec-1");

        var citedSources = answer.evidence()
            .stream()
            .filter(RetrievalSource.class::isInstance)
            .map(RetrievalSource.class::cast)
            .filter(source -> source.metadata().get(CitedQueryAugmenter.CITATION_INDEX_METADATA_KEY) instanceof Number)
            .sorted(Comparator.comparingInt(
                    source -> ((Number) source.metadata().get(CitedQueryAugmenter.CITATION_INDEX_METADATA_KEY))
                        .intValue()))
            .toList();
        var citation = CitationVerifier.verify(answer.answer(), citedSources.size());

        assertThat(citation.isGrounded()).isTrue();
        assertThat(citation.referencedSources(citedSources)).extracting(RetrievalSource::sourceId)
            .containsExactly("考勤制度", "年假制度");
    }

    @Test
    void supportsCustomInstructionsAndRejectsBlankOnes() {
        var augmenter = CitedQueryAugmenter.builder()
            .instruction("严格按资料作答。")
            .emptyContextInstruction("暂无相关资料。")
            .build();

        assertThat(augmenter.augment(new Query("Q"), List.of(Document.builder().id("d1").text("正文").build())).text())
            .startsWith("严格按资料作答。");
        assertThat(augmenter.augment(new Query("Q"), List.of()).text()).startsWith("暂无相关资料。");

        assertThatIllegalArgumentException().isThrownBy(() -> CitedQueryAugmenter.builder().instruction(" "));
        assertThatIllegalArgumentException()
            .isThrownBy(() -> CitedQueryAugmenter.builder().emptyContextInstruction(""));
    }

    @Test
    void refusesFabricationOnEmptyContextByDefaultAndSupportsPassThrough() {
        var strict = CitedQueryAugmenter.builder().build();
        var refused = strict.augment(new Query("未知制度怎么算？"), List.of());
        assertThat(refused.text()).contains("未找到相关依据").contains("未知制度怎么算？");

        var passThrough = CitedQueryAugmenter.builder().allowEmptyContext(true).build();
        var original = new Query("你好");
        assertThat(passThrough.augment(original, List.of())).isSameAs(original);
    }

}
