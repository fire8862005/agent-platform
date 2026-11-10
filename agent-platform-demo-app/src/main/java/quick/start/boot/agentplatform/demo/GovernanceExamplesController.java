package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.core.EvidenceRecord;
import quick.start.boot.agentplatform.springai.AgentExecutionException;
import quick.start.boot.agentplatform.springai.AgentRequestExecutor;
import quick.start.boot.agentplatform.web.defaultprotocol.AgentSseEventNames;
import quick.start.boot.agentplatform.web.AgentSseSupport;
import java.time.Duration;
import java.util.List;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;

/** 确定性治理示例，不调用模型或远程系统。 */
@RestController
@RequestMapping("/api/examples/governance")
public class GovernanceExamplesController {

    private final AgentRequestExecutor executor;

    private final ToolCallbackProvider localTools;

    private final AgentSseSupport sse;

    public GovernanceExamplesController(AgentRequestExecutor executor,
            @Qualifier("localCustomerTools") ToolCallbackProvider localTools, AgentSseSupport sse) {
        this.executor = executor;
        this.localTools = localTools;
        this.sse = sse;
    }

    @GetMapping("/blocked")
    public ExecutionResult<String> blocked() {
        return executor.call(execution -> {
            execution.markBlocked();
            return new ExecutionResult<>(execution.executionId(), "演示业务规则拦截", execution.evidence());
        });
    }

    @GetMapping("/failure")
    public ExecutionResult<String> failure() {
        return executor.call(execution -> {
            execution.wrap(localTools.getToolCallbacks()[0]).call("{\"customerId\":\"C1001\"}");
            throw new IllegalStateException("演示工具成功后的后续失败");
        });
    }

    @GetMapping("/delay")
    public ExecutionResult<String> delay() {
        return executor.call(execution -> {
            try {
                Thread.sleep(Duration.ofSeconds(5));
            }
            catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("演示等待被中断", error);
            }
            return new ExecutionResult<>(execution.executionId(), "演示等待结束", execution.evidence());
        });
    }

    @GetMapping(value = "/idle", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<LabEvent>> idle() {
        return deliver(executor
            .stream(execution -> Flux.just(new LabEvent(execution.executionId(), 0L, "演示后续无信号，等待空闲超时。", List.of()))
                .concatWith(Flux.never())));
    }

    @GetMapping(value = "/ticks", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<LabEvent>> ticks() {
        return deliver(executor.stream(execution -> Flux.interval(Duration.ofMillis(100))
            .map(index -> new LabEvent(execution.executionId(), index, null, List.of()))));
    }

    private Flux<ServerSentEvent<LabEvent>> deliver(Flux<LabEvent> values) {
        // SSE 错误协议属于 demo；executor 保留原生 onError，业务自行决定如何交付。
        return sse.adapt(values, value -> ServerSentEvent.builder(value).event(DemoSseEventNames.TICK).build(),
                error -> {
                    var failure = error instanceof AgentExecutionException executionError ? executionError : null;
                    return ServerSentEvent
                        .builder(new LabEvent(failure == null ? null : failure.executionId(), null,
                                DemoSseMessages.GOVERNANCE_FAILED, failure == null ? List.of() : failure.evidence()))
                        .event(AgentSseEventNames.ERROR)
                        .build();
                });
    }

    public record LabEvent(String executionId, Long value, String notice, List<EvidenceRecord> evidence) {
    }

}
