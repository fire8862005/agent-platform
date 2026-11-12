package quick.start.boot.agentplatform.springai.context;

import java.util.List;

/** 单次模型输入的预算处理结果；只包含估算和段 ID，不包含上下文正文。 */
public record ContextBudgetDecision(long initialEstimatedInputTokens, long finalEstimatedInputTokens, int inputLimit,
        List<String> omittedSectionIds, boolean accepted) {

    public ContextBudgetDecision {
        if (initialEstimatedInputTokens < 0 || finalEstimatedInputTokens < 0 || inputLimit < 0)
            throw new IllegalArgumentException("context budget decision values must not be negative");
        omittedSectionIds = List.copyOf(omittedSectionIds);
    }

}
