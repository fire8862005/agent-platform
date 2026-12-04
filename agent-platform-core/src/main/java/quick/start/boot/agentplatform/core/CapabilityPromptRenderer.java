package quick.start.boot.agentplatform.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.function.ToIntFunction;
import java.util.stream.Collectors;

/**
 * 将只读能力描述渲染为不可变 {@link RenderedCandidates}，确保写入 Prompt 的能力与 Planner 执行白名单严格一致。
 */
public final class CapabilityPromptRenderer {

    public RenderedCandidates renderFull(List<BusinessQueryCatalog.CapabilityDescription> descriptions) {
        Objects.requireNonNull(descriptions, "descriptions");
        var lines = new ArrayList<String>(descriptions.size());
        var ids = new ArrayList<String>(descriptions.size());
        for (var capability : descriptions) {
            Objects.requireNonNull(capability, "capability");
            lines.add(formatDescription(capability));
            ids.add(capability.id());
        }
        return new RenderedCandidates(String.join("\n", lines), ids, 0);
    }

    public RenderedCandidates renderFull(List<BusinessQueryCatalog.CapabilityDescription> descriptions,
            ToIntFunction<String> tokenEstimator, int maxTokens) {
        Objects.requireNonNull(descriptions, "descriptions");
        Objects.requireNonNull(tokenEstimator, "tokenEstimator");
        if (maxTokens <= 0) {
            throw new IllegalArgumentException("maxTokens must be positive");
        }
        var rendered = renderFull(descriptions);
        int tokens = estimateTokens(tokenEstimator, rendered.promptText());
        if (tokens > maxTokens) {
            throw new BudgetExceededException(tokens, maxTokens);
        }
        return new RenderedCandidates(rendered.promptText(), rendered.includedIds(), tokens);
    }

    public RenderedCandidates renderSubset(List<BusinessQueryCatalog.CapabilityDescription> descriptions,
            List<String> orderedCandidateIds, ToIntFunction<String> tokenEstimator, int maxTokens) {
        Objects.requireNonNull(descriptions, "descriptions");
        Objects.requireNonNull(orderedCandidateIds, "orderedCandidateIds");
        Objects.requireNonNull(tokenEstimator, "tokenEstimator");
        if (maxTokens <= 0) {
            throw new IllegalArgumentException("maxTokens must be positive");
        }
        var byId = new LinkedHashMap<String, BusinessQueryCatalog.CapabilityDescription>();
        for (var capability : descriptions) {
            Objects.requireNonNull(capability, "capability");
            byId.put(capability.id(), capability);
        }
        var includedLines = new ArrayList<String>();
        var includedIds = new ArrayList<String>();
        int currentTokens = 0;
        for (var candidateId : orderedCandidateIds) {
            var capability = byId.get(candidateId);
            if (capability == null || includedIds.contains(candidateId)) {
                continue;
            }
            var nextLines = new ArrayList<>(includedLines);
            nextLines.add(formatDescription(capability));
            int nextTokens = estimateTokens(tokenEstimator, String.join("\n", nextLines));
            if (nextTokens > maxTokens) {
                break;
            }
            includedLines = nextLines;
            includedIds.add(candidateId);
            currentTokens = nextTokens;
        }
        return new RenderedCandidates(String.join("\n", includedLines), includedIds, currentTokens);
    }

    public static String formatDescription(BusinessQueryCatalog.CapabilityDescription capability) {
        var parameters = capability.parameters()
            .stream()
            .map(parameter -> parameter.name() + " (" + (parameter.required() ? "required" : "optional") + "): "
                    + parameter.description())
            .collect(Collectors.joining("; "));
        var routingHints = capability.routingHints().isEmpty() ? ""
                : "; routing hints: " + String.join("; ", capability.routingHints());
        return capability.id() + ": " + capability.description() + routingHints + "; parameters: "
                + (parameters.isEmpty() ? "none" : parameters);
    }

    private static int estimateTokens(ToIntFunction<String> tokenEstimator, String text) {
        int tokens = tokenEstimator.applyAsInt(text);
        if (tokens < 0) {
            throw new IllegalStateException("Token estimator returned a negative count: " + tokens);
        }
        return tokens;
    }

    public static final class BudgetExceededException extends RuntimeException {

        private final int estimatedTokens;

        private final int maxTokens;

        public BudgetExceededException(int estimatedTokens, int maxTokens) {
            super("Capability prompt exceeds token budget: " + estimatedTokens + " > " + maxTokens);
            this.estimatedTokens = estimatedTokens;
            this.maxTokens = maxTokens;
        }

        public int estimatedTokens() {
            return estimatedTokens;
        }

        public int maxTokens() {
            return maxTokens;
        }

    }

}
