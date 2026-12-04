package quick.start.boot.agentplatform.core;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** 不可变的 Planner 候选渲染快照；仅允许同包框架渲染器构造。 */
public final class RenderedCandidates {

    private final String promptText;

    private final List<String> includedIds;

    private final Set<String> includedIdSet;

    private final int estimatedTokens;

    RenderedCandidates(String promptText, List<String> includedIds, int estimatedTokens) {
        this.promptText = Objects.requireNonNull(promptText, "promptText");
        Objects.requireNonNull(includedIds, "includedIds");
        var unique = new LinkedHashSet<String>();
        for (var id : includedIds) {
            if (id == null || id.isBlank()) {
                throw new IllegalArgumentException("included capability id must not be blank");
            }
            if (!unique.add(id)) {
                throw new IllegalArgumentException("duplicate included capability id: " + id);
            }
        }
        if (estimatedTokens < 0) {
            throw new IllegalArgumentException("estimatedTokens must not be negative");
        }
        this.includedIds = List.copyOf(unique);
        this.includedIdSet = Set.copyOf(unique);
        this.estimatedTokens = estimatedTokens;
    }

    public String promptText() {
        return promptText;
    }

    public List<String> includedIds() {
        return includedIds;
    }

    public int estimatedTokens() {
        return estimatedTokens;
    }

    boolean contains(String capabilityId) {
        return capabilityId != null && includedIdSet.contains(capabilityId);
    }

}
