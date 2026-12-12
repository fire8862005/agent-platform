package quick.start.boot.agentplatform.springai.rag;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.function.Function;
import java.util.function.IntPredicate;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import quick.start.boot.agentplatform.core.EvidenceRecord;
import quick.start.boot.agentplatform.core.EvidenceTrace;
import quick.start.boot.agentplatform.core.RetrievalSource;
import quick.start.boot.agentplatform.springai.AgentClient.Answer;
import quick.start.boot.agentplatform.springai.AnswerEvidenceStatus;
import quick.start.boot.agentplatform.springai.EvidencePolicy;

/**
 * 回答中的引用编号（如 {@code [1]}、{@code [2]}）核验工具。
 * <p>
 * 用于在生成完成后确定性地检出模型伪造的越界编号（包括 5 位及超过 {@code int} 范围的任意长度数字编号）， 并按实际引用顺序提取来源子集。
 */
public final class CitationVerifier {

    private static final Pattern CITATION_PATTERN = Pattern.compile("\\[(\\d+)]");

    private static final String MISSING_OR_INVALID_CITATIONS = "answer has missing or invalid citations";

    private static final EvidencePolicy GROUNDED_POLICY = new GroundedEvidencePolicy();

    private CitationVerifier() {
    }

    /**
     * 校验回答文本中的 1-based 引用编号是否全部落入 {@code 1..sourceCount}。
     */
    public static Result verify(String answer, int sourceCount) {
        if (sourceCount < 0) {
            throw new IllegalArgumentException("sourceCount must not be negative");
        }
        return verify(answer, index -> index >= 1 && index <= sourceCount);
    }

    private static Result verify(String answer, IntPredicate allowed) {
        if (answer == null || answer.isBlank()) {
            return new Result(List.of(), List.of());
        }
        var valid = new LinkedHashSet<Integer>();
        var invalid = new LinkedHashSet<BigInteger>();
        Matcher matcher = CITATION_PATTERN.matcher(answer);
        while (matcher.find()) {
            BigInteger value = new BigInteger(matcher.group(1));
            if (value.bitLength() < 32 && allowed.test(value.intValueExact())) {
                valid.add(value.intValueExact());
            }
            else {
                invalid.add(value);
            }
        }
        return new Result(List.copyOf(valid), List.copyOf(invalid));
    }

    /** 按成功检索来源的显式 citationIndex 核验回答引用有效性。 */
    public static Result verify(Answer answer) {
        Objects.requireNonNull(answer, "answer");
        Map<Integer, RetrievalSource> sources = indexedSources(answer);
        return verify(answer.answer(), sources::containsKey);
    }

    /** 从已认可回答中按首次合法引用顺序提取来源子集，不做额外策略判定。 */
    public static List<RetrievalSource> referencedSources(Answer answer) {
        Objects.requireNonNull(answer, "answer");
        Map<Integer, RetrievalSource> sources = indexedSources(answer);
        Result result = verify(answer.answer(), sources::containsKey);
        return result.validIndices().stream().map(sources::get).toList();
    }

    /** 返回要求有效引用的严格证据策略；普通回答与覆盖回答均基于本轮真实证据重建并核验。 */
    public static EvidencePolicy groundedEvidencePolicy() {
        return GROUNDED_POLICY;
    }

    /** 按增强器分配的编号核验回答，只投影实际引用的成功来源；公开字段由应用选择。 */
    public static <T> Projection<T> project(Answer answer, Function<RetrievalSource, T> publicSource) {
        return project(answer, answer.answer(), publicSource);
    }

    /** 仅验证业务解码后的正文，编号和可见来源始终取自原始执行证据。 */
    public static <T> Projection<T> project(Answer answer, String body, Function<RetrievalSource, T> publicSource) {
        Objects.requireNonNull(answer, "answer");
        Objects.requireNonNull(publicSource, "publicSource");
        Map<Integer, RetrievalSource> sources = indexedSources(answer);
        Result result = verify(body, sources::containsKey);
        List<T> selected = result.validIndices().stream().map(index -> publicSource.apply(sources.get(index))).toList();
        return new Projection<>(result, selected);
    }

    private static Map<Integer, RetrievalSource> indexedSources(Answer answer) {
        var sources = new LinkedHashMap<Integer, RetrievalSource>();
        for (EvidenceRecord record : answer.evidence()) {
            if (record instanceof RetrievalSource source && source.status() == EvidenceRecord.Status.SUCCEEDED
                    && source.metadata().get(CitedQueryAugmenter.CITATION_INDEX_METADATA_KEY) instanceof Integer index
                    && index > 0) {
                if (sources.putIfAbsent(index, source) != null) {
                    throw new IllegalArgumentException("duplicate citationIndex: " + index);
                }
            }
        }
        return sources;
    }

    private static final class GroundedEvidencePolicy extends EvidencePolicy {

        @Override
        public Answer evaluate(String answer, EvidenceTrace trace, String executionId) {
            return verifyGrounded(super.evaluate(answer, trace, executionId));
        }

        @Override
        public Answer evaluateOverride(Answer override, EvidenceTrace trace, String executionId) {
            Objects.requireNonNull(override, "override");
            if (override.evidenceStatus() == AnswerEvidenceStatus.BLOCKED) {
                throw new IllegalStateException(MISSING_OR_INVALID_CITATIONS);
            }
            return verifyGrounded(super.evaluate(override.answer(), trace, executionId));
        }

        private static Answer verifyGrounded(Answer candidate) {
            if (candidate.evidenceStatus() == AnswerEvidenceStatus.BLOCKED || !verifyOrWrap(candidate).isGrounded()) {
                throw new IllegalStateException(MISSING_OR_INVALID_CITATIONS);
            }
            return candidate;
        }

        private static Result verifyOrWrap(Answer candidate) {
            try {
                return CitationVerifier.verify(candidate);
            }
            catch (IllegalArgumentException duplicateError) {
                throw new IllegalStateException(MISSING_OR_INVALID_CITATIONS, duplicateError);
            }
        }

    }

    public record Projection<T>(Result verification, List<T> sources) {

        public Projection {
            Objects.requireNonNull(verification, "verification");
            sources = List.copyOf(sources);
        }

    }

    public record Result(List<Integer> validIndices, List<BigInteger> invalidIndices) {

        public Result {
            validIndices = List.copyOf(Objects.requireNonNull(validIndices, "validIndices"));
            invalidIndices = List.copyOf(Objects.requireNonNull(invalidIndices, "invalidIndices"));
        }

        public boolean hasAnyCitation() {
            return !validIndices.isEmpty() || !invalidIndices.isEmpty();
        }

        public boolean hasInvalidCitations() {
            return !invalidIndices.isEmpty();
        }

        /** 无任何越界或非法编号时返回 {@code true}。 */
        public boolean isValid() {
            return invalidIndices.isEmpty();
        }

        /** 至少包含一条合法引用且没有任何非法编号时返回 {@code true}。 */
        public boolean isGrounded() {
            return !validIndices.isEmpty() && invalidIndices.isEmpty();
        }

        /** 按回答中首次出现的合法引用顺序，从来源列表提取实际被引用的子集。 */
        public <T> List<T> referencedSources(List<T> sources) {
            Objects.requireNonNull(sources, "sources");
            var selected = new ArrayList<T>(validIndices.size());
            for (int index : validIndices) {
                if (index >= 1 && index <= sources.size()) {
                    selected.add(sources.get(index - 1));
                }
            }
            return List.copyOf(selected);
        }

    }

}
