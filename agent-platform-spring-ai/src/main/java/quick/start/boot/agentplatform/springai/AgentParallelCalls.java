package quick.start.boot.agentplatform.springai;

import java.util.List;
import java.util.Comparator;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/** 只调度已有受治理子调用，不另建执行器、权限或预算。 */
final class AgentParallelCalls {

    private AgentParallelCalls() {
    }

    static List<AgentChildResult> call(AgentRequestContext owner, List<AgentRequest> requests, int maxConcurrency,
            AgentChildFailureMode failureMode) {
        Objects.requireNonNull(failureMode, "failureMode");
        if (maxConcurrency < 1) {
            throw new IllegalArgumentException("maxConcurrency must be positive");
        }
        var inputs = List.copyOf(requests);
        inputs.forEach(owner::validateChild);
        owner.ensureActive();
        return Flux.range(0, inputs.size())
            .flatMap(index -> invoke(owner, inputs.get(index), index, failureMode), maxConcurrency, 1)
            .collectSortedList(Comparator.comparingInt(AgentChildResult::index))
            .timeout(owner.remaining())
            .timeout(owner.termination().thenReturn(0L),
                    Mono.error(new CancellationException("parent execution ended")))
            .block();
    }

    private static Mono<AgentChildResult> invoke(AgentRequestContext owner, AgentRequest request, int index,
            AgentChildFailureMode failureMode) {
        Mono<AgentChildResult> result = Mono
            .<AgentChildResult>fromCallable(
                    () -> new AgentChildResult.Success(index, request.metadata().agentId(), owner.callAgent(request)))
            .subscribeOn(Schedulers.boundedElastic());
        if (failureMode == AgentChildFailureMode.COLLECT) {
            result = result.onErrorResume(error -> {
                owner.ensureActive();
                return Mono.just(new AgentChildResult.Failure(index, request.metadata().agentId(), error));
            });
        }
        return result;
    }

}
