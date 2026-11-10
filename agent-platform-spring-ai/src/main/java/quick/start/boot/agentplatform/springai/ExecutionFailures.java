package quick.start.boot.agentplatform.springai;

/** 保留执行主错误，清理错误只作为附加信息；同一错误不能附加给自身。 */
final class ExecutionFailures {

    private ExecutionFailures() {
    }

    static void suppress(Throwable primary, Throwable secondary) {
        if (primary != secondary) {
            primary.addSuppressed(secondary);
        }
    }

}
