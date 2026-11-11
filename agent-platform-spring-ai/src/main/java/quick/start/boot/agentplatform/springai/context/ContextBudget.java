package quick.start.boot.agentplatform.springai.context;

/** 单次模型输入预算；不是任务累计计费预算。 */
public record ContextBudget(int windowTokens, int reservedOutputTokens, int safetyMarginTokens) {

    public ContextBudget {
        if (windowTokens < 1 || reservedOutputTokens < 1 || safetyMarginTokens < 0
                || (long) reservedOutputTokens + safetyMarginTokens >= windowTokens) {
            throw new IllegalArgumentException("invalid context budget");
        }
    }

    public int inputLimit() {
        return windowTokens - reservedOutputTokens - safetyMarginTokens;
    }

}
