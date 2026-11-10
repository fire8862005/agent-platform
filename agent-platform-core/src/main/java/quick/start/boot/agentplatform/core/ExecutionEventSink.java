package quick.start.boot.agentplatform.core;

/**
 * 可选的执行观察端口。同一执行串行通知，不同执行可能并发；实现应快速返回并自行管理排队和重试。
 * 通知失败不改变执行结果，不提供持久化或恰好一次投递保证。强一致业务写入使用执行生命周期。
 */
@FunctionalInterface
public interface ExecutionEventSink {

    ExecutionEventSink NOOP = event -> {
    };

    void accept(AgentExecutionEvent event);

}
