package quick.start.boot.agentplatform.springai.rag;

import java.math.BigInteger;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import quick.start.boot.agentplatform.core.EvidenceRecord;
import quick.start.boot.agentplatform.core.EvidenceTrace;
import quick.start.boot.agentplatform.core.RetrievalSource;
import quick.start.boot.agentplatform.springai.AgentClient.Answer;
import quick.start.boot.agentplatform.springai.AnswerEvidenceStatus;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

class CitationVerifierTest {

    @Test
    void structuredBodyCannotBorrowCitationsFromOtherJsonFields() {
        var raw = new Answer("{\"comment\":\"[1]\",\"answer\":\"text\"}",
                AnswerEvidenceStatus.RETRIEVAL_SOURCE_AVAILABLE, null,
                List.of(cited("first", 1, EvidenceRecord.Status.SUCCEEDED)), "run");
        assertThat(CitationVerifier.project(raw, "text", RetrievalSource::sourceId).verification().isGrounded())
            .isFalse();
        assertThat(CitationVerifier.project(raw, "text[1]", RetrievalSource::sourceId).sources())
            .containsExactly("first");
        assertThat(CitationVerifier.project(raw, "text[2]", RetrievalSource::sourceId)
            .verification()
            .hasInvalidCitations()).isTrue();
    }

    @Test
    void validatesInRangeCitationsAndExtractsReferencedSourcesInOrder() {
        var result = CitationVerifier.verify("调休需提前 2 个工作日申请[2]，年假需提前 3 个工作日[1][2]。", 2);

        assertThat(result.isValid()).isTrue();
        assertThat(result.isGrounded()).isTrue();
        assertThat(result.hasInvalidCitations()).isFalse();
        assertThat(result.validIndices()).containsExactly(2, 1);
        assertThat(result.invalidIndices()).isEmpty();
        assertThat(result.referencedSources(List.of("年假制度", "考勤制度"))).containsExactly("考勤制度", "年假制度");
    }

    @Test
    void detectsOutOfRangeAndZeroCitations() {
        var result = CitationVerifier.verify("结论来自[1]、[0]和伪造的[9]。", 2);

        assertThat(result.isValid()).isFalse();
        assertThat(result.isGrounded()).isFalse();
        assertThat(result.hasInvalidCitations()).isTrue();
        assertThat(result.validIndices()).containsExactly(1);
        assertThat(result.invalidIndices()).containsExactly(BigInteger.ZERO, BigInteger.valueOf(9));
    }

    @Test
    void detectsFiveDigitAndOverflowingNumericCitations() {
        var result = CitationVerifier.verify("结论来自[1]，伪造[10000]、超大[99999999999999999999]与零值[00000]。", 1);

        assertThat(result.isValid()).isFalse();
        assertThat(result.isGrounded()).isFalse();
        assertThat(result.hasInvalidCitations()).isTrue();
        assertThat(result.validIndices()).containsExactly(1);
        assertThat(result.invalidIndices()).containsExactly(BigInteger.valueOf(10000),
                new BigInteger("99999999999999999999"), BigInteger.ZERO);
    }

    @Test
    void handlesBlankAnswerAndZeroSources() {
        var emptyAnswer = CitationVerifier.verify("   ", 2);
        assertThat(emptyAnswer.isValid()).isTrue();
        assertThat(emptyAnswer.isGrounded()).isFalse();
        assertThat(emptyAnswer.hasAnyCitation()).isFalse();

        var fabricatedWithNoSources = CitationVerifier.verify("答案[1]", 0);
        assertThat(fabricatedWithNoSources.isValid()).isFalse();
        assertThat(fabricatedWithNoSources.invalidIndices()).containsExactly(BigInteger.ONE);

        assertThatIllegalArgumentException().isThrownBy(() -> CitationVerifier.verify("ok", -1));
    }

    @Test
    void projectsOnlyReferencedSuccessfulSourcesUsingExplicitIndices() {
        var third = cited("third", 3, EvidenceRecord.Status.SUCCEEDED);
        var first = cited("first", 1, EvidenceRecord.Status.SUCCEEDED);
        var uncited = new RetrievalSource("search", "uncited", null, null, null, null, Map.of("title", "uncited"),
                EvidenceRecord.Status.SUCCEEDED, Instant.EPOCH, 0);
        var answer = new Answer("Third [3], first [1], third again [3].",
                AnswerEvidenceStatus.RETRIEVAL_SOURCE_AVAILABLE, null, List.of(third, uncited, first), "run");

        var projection = CitationVerifier.project(answer, source -> source.metadata().get("title"));

        assertThat(projection.verification().isGrounded()).isTrue();
        assertThat(projection.verification().validIndices()).containsExactly(3, 1);
        assertThat(projection.sources()).containsExactly("third", "first");
    }

    @Test
    void treatsMissingOrFailedCitationIndicesAsInvalidWithoutRenumbering() {
        var answer = new Answer("Missing [2], existing [3], failed [4], invalid [10000].",
                AnswerEvidenceStatus.RETRIEVAL_SOURCE_AVAILABLE, null,
                List.of(cited("first", 1, EvidenceRecord.Status.SUCCEEDED),
                        cited("third", 3, EvidenceRecord.Status.SUCCEEDED),
                        cited("failed", 4, EvidenceRecord.Status.FAILED)),
                "run");

        var projection = CitationVerifier.project(answer, RetrievalSource::sourceId);

        assertThat(projection.verification().isGrounded()).isFalse();
        assertThat(projection.verification().invalidIndices()).containsExactly(BigInteger.valueOf(2),
                BigInteger.valueOf(4), BigInteger.valueOf(10000));
        assertThat(projection.sources()).containsExactly("third");
    }

    @Test
    void rejectsAmbiguousDuplicateCitationIndices() {
        var answer = new Answer("Answer [1].", AnswerEvidenceStatus.RETRIEVAL_SOURCE_AVAILABLE, null, List
            .of(cited("first", 1, EvidenceRecord.Status.SUCCEEDED), cited("other", 1, EvidenceRecord.Status.SUCCEEDED)),
                "run");

        assertThatIllegalArgumentException()
            .isThrownBy(() -> CitationVerifier.project(answer, RetrievalSource::sourceId))
            .withMessageContaining("duplicate citationIndex");
    }

    @Test
    void ignoresUnnumberedMalformedAndNonRetrievalEvidence() {
        var tool = new quick.start.boot.agentplatform.core.ToolEvidence("lookup", "tool", Map.of(), "private",
                EvidenceRecord.Status.SUCCEEDED, Instant.EPOCH, 0);
        var malformed = new RetrievalSource("search", "malformed", null, null, null, null,
                Map.of(CitedQueryAugmenter.CITATION_INDEX_METADATA_KEY, "1"), EvidenceRecord.Status.SUCCEEDED,
                Instant.EPOCH, 0);
        var answer = new Answer("Zero [0], malformed [1], existing [2].",
                AnswerEvidenceStatus.RETRIEVAL_SOURCE_AVAILABLE, null,
                List.of(tool, malformed, cited("zero", 0, EvidenceRecord.Status.SUCCEEDED),
                        cited("second", 2, EvidenceRecord.Status.SUCCEEDED)),
                "run");

        var projection = CitationVerifier.project(answer, RetrievalSource::sourceId);

        assertThat(projection.verification().invalidIndices()).containsExactly(BigInteger.ZERO, BigInteger.ONE);
        assertThat(projection.sources()).containsExactly("second");
    }

    @Test
    void verifyAndReferencedSourcesOperateDirectlyOnAnswerWithoutDuplicatingValidation() {
        var third = cited("third", 3, EvidenceRecord.Status.SUCCEEDED);
        var first = cited("first", 1, EvidenceRecord.Status.SUCCEEDED);
        var answer = new Answer("Third [3], first [1], third again [3].",
                AnswerEvidenceStatus.RETRIEVAL_SOURCE_AVAILABLE, null, List.of(third, first), "run");

        var verified = CitationVerifier.verify(answer);
        assertThat(verified.isGrounded()).isTrue();
        assertThat(verified.validIndices()).containsExactly(3, 1);

        assertThat(CitationVerifier.referencedSources(answer)).extracting(RetrievalSource::sourceId)
            .containsExactly("third", "first");
    }

    @Test
    void groundedEvidencePolicyRebuildsFromRealTraceRejectsBlockedAndWrapsDuplicateCitationIndex() {
        var policy = CitationVerifier.groundedEvidencePolicy();
        var trace = new EvidenceTrace();
        trace.add(cited("real-1", 1, EvidenceRecord.Status.SUCCEEDED));

        // Normal grounded answer succeeds
        var ok = policy.evaluate("Grounded [1][1].", trace, "exec-real");
        assertThat(ok.executionId()).isEqualTo("exec-real");
        assertThat(CitationVerifier.referencedSources(ok)).extracting(RetrievalSource::sourceId)
            .containsExactly("real-1");

        // Missing or invalid citations fail with fixed message
        assertThatIllegalStateException().isThrownBy(() -> policy.evaluate("No citations", trace, "exec-real"))
            .withMessage("answer has missing or invalid citations");
        assertThatIllegalStateException().isThrownBy(() -> policy.evaluate("Out of range [2]", trace, "exec-real"))
            .withMessage("answer has missing or invalid citations");

        // Override BLOCKED is rejected even when trace has valid source
        var blockedOverride = new Answer("Grounded [1]", AnswerEvidenceStatus.BLOCKED, "blocked", trace.snapshot(),
                "exec-other");
        assertThatIllegalStateException().isThrownBy(() -> policy.evaluateOverride(blockedOverride, trace, "exec-real"))
            .withMessage("answer has missing or invalid citations");

        // Override with forged source cannot self-certify; rebuilt using real trace and
        // real executionId
        var forged = cited("forged-1", 1, EvidenceRecord.Status.SUCCEEDED);
        var override = new Answer("Answer [1]", AnswerEvidenceStatus.RETRIEVAL_SOURCE_AVAILABLE, "forged-notice",
                List.of(forged), "exec-forged");
        var rebuilt = policy.evaluateOverride(override, trace, "exec-real");
        assertThat(rebuilt.executionId()).isEqualTo("exec-real");
        assertThat(CitationVerifier.referencedSources(rebuilt)).extracting(RetrievalSource::sourceId)
            .containsExactly("real-1");

        // Override against empty trace fails
        assertThatIllegalStateException()
            .isThrownBy(() -> policy.evaluateOverride(override, new EvidenceTrace(), "exec-real"))
            .withMessage("answer has missing or invalid citations");

        // Duplicate citationIndex: verify() still throws IllegalArgumentException; policy
        // wraps in IllegalStateException
        var dupTrace = new EvidenceTrace();
        dupTrace.add(cited("a", 1, EvidenceRecord.Status.SUCCEEDED));
        dupTrace.add(cited("b", 1, EvidenceRecord.Status.SUCCEEDED));
        assertThatIllegalStateException().isThrownBy(() -> policy.evaluate("Dup [1]", dupTrace, "exec-dup"))
            .withMessage("answer has missing or invalid citations")
            .withCauseInstanceOf(IllegalArgumentException.class)
            .havingCause()
            .withMessage("duplicate citationIndex: 1");
    }

    private static RetrievalSource cited(String id, int index, EvidenceRecord.Status status) {
        return new RetrievalSource("search", id, null, null, null, null,
                Map.of(CitedQueryAugmenter.CITATION_INDEX_METADATA_KEY, index, "title", id, "private", "internal"),
                status, Instant.EPOCH, 0);
    }

}
