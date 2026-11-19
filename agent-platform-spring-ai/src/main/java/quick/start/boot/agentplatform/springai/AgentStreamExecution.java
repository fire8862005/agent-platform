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
            // Also closes if validation fails or delivery is cancelled before the
            // executor starts.
            return Flux.defer(() -> source.apply(tools)).doOnTerminate(tools::close).doOnCancel(tools::close);
        });
    }

    /** Lazily starts the execution. A handle permits exactly one subscription. */
    public Flux<AgentStreamEvent> events() {
        return events;
    }

    /**
     * Completes once managed synchronous tool callbacks can no longer enter and all that
     * entered have returned, including on error or cancellation. Independent of event
     * delivery; does not start execution or wait for remote/background work. Schedule
     * blocking follow-up work separately.
     */
    public Mono<Void> toolsDrained() {
        return tools.drained();
    }

}
