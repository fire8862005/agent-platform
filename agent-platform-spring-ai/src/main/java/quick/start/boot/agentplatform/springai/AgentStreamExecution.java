package quick.start.boot.agentplatform.springai;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/** 一次可观察同步工具退出的流式执行。 */
public final class AgentStreamExecution {

    private final Flux<AgentStreamEvent> events;

    private final ManagedToolCalls tools = new ManagedToolCalls();

    AgentStreamExecution(Function<ManagedToolCalls, Flux<AgentStreamEvent>> source) {
        var started = new AtomicBoolean();
        events = Flux.defer(() -> {
            if (!started.compareAndSet(false, true)) {
                return Flux.error(new IllegalStateException("stream execution permits only one subscription"));
            }
            // 即使校验失败，或事件订阅在执行器启动前被取消，也会关闭工具入口。
            return Flux.defer(() -> source.apply(tools)).doOnTerminate(tools::close).doOnCancel(tools::close);
        });
    }

    /**
     * 订阅时才启动执行。每个句柄只允许订阅一次。
     */
    public Flux<AgentStreamEvent> events() {
        return events;
    }

    /**
     * 受管同步工具入口不再接受调用且所有已进入的回调均已退出时完成，包括失败和取消场景。
     * <p>
     * 此信号独立于事件推送，不会启动执行，也不等待远端或后台工作。后续阻塞操作应另行调度。
     */
    public Mono<Void> toolsDrained() {
        return tools.drained();
    }

}
