package quick.start.boot.agentplatform.springai;

/** 内部预算诊断使用固定原因，不根据异常消息猜测业务语义。 */
final class ExecutionLimitException extends IllegalStateException {

    enum Reason {

        TOOL_BUDGET_EXHAUSTED("shared tool budget exhausted"), CHILD_BUDGET_EXHAUSTED("shared child budget exhausted"),
        DELEGATION_DEPTH_EXHAUSTED("delegation depth exhausted"),
        SCOPE_TOOL_BUDGET_EXHAUSTED("scope tool budget exhausted"),
        SCOPE_CHILD_BUDGET_EXHAUSTED("scope child budget exhausted"),
        SCOPE_DEPTH_EXHAUSTED("scope delegation depth exhausted"),
        SCOPE_ROUND_BUDGET_EXHAUSTED("scope round budget exhausted");

        private final String message;

        Reason(String message) {
            this.message = message;
        }

    }

    private final Reason reason;

    ExecutionLimitException(Reason reason) {
        super(reason.message);
        this.reason = reason;
    }

    Reason reason() {
        return reason;
    }

}
