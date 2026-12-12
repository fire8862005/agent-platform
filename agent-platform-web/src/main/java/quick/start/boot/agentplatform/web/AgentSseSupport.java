package quick.start.boot.agentplatform.web;

import quick.start.boot.agentplatform.springai.AgentStreamEvent;
import quick.start.boot.agentplatform.springai.AgentClient;
import quick.start.boot.agentplatform.web.defaultprotocol.AgentSsePayload;
import quick.start.boot.agentplatform.web.defaultprotocol.DefaultAgentSseEventMapper;
import quick.start.boot.agentplatform.web.config.AgentSseProperties;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.springframework.http.codec.ServerSentEvent;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

/** 可选的 SSE 交付适配；不启动执行、不重试，也不改变上游治理终态。 */
public final class AgentSseSupport {

    private static final String HEARTBEAT_COMMENT = "keep-alive";

    private final AgentSseProperties properties;

    private final AgentSseEventMapper<AgentSsePayload> defaults = new DefaultAgentSseEventMapper();

    public AgentSseSupport(AgentSseProperties properties) {
        this.properties = Objects.requireNonNull(properties, "properties");
    }

    public Flux<ServerSentEvent<AgentSsePayload>> adapt(Flux<? extends AgentStreamEvent> source) {
        return adapt(source, defaults);
    }

    /** 只替换成功终态的数据。Delta 沿用默认协议，私有或未核验的增量须由调用方预先过滤。 */
    public Flux<ServerSentEvent<Object>> adaptAnswer(Flux<? extends AgentStreamEvent> source,
            Function<AgentClient.Answer, ?> projection) {
        Objects.requireNonNull(projection, "projection");
        return adapt(source, new AgentSseEventMapper<Object>() {
            public ServerSentEvent<Object> map(AgentStreamEvent event) {
                var mapped = defaults.map(event);
                Object data = event instanceof AgentStreamEvent.Complete complete
                        ? Objects.requireNonNull(projection.apply(complete.result()), "public reply") : mapped.data();
                return ServerSentEvent.builder(data).event(mapped.event()).build();
            }

            public ServerSentEvent<Object> mapError(Throwable error, String executionId) {
                var mapped = defaults.mapError(error, executionId);
                return ServerSentEvent.<Object>builder(mapped.data()).event(mapped.event()).build();
            }
        });
    }

    public <T> Flux<ServerSentEvent<T>> adapt(Flux<? extends AgentStreamEvent> source, AgentSseEventMapper<T> mapper) {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(mapper, "mapper");
        return Flux.defer(() -> {
            var executionId = new AtomicReference<String>();
            return adapt(source, event -> {
                executionId.set(event.executionId());
                return mapper.map(event);
            }, error -> mapper.mapError(error, executionId.get()));
        });
    }

    /** 任意原生 Flux 也可使用相同的交付机制；事件协议由业务映射函数决定。 */
    public <S, T> Flux<ServerSentEvent<T>> adapt(Flux<S> source, Function<? super S, ServerSentEvent<T>> events,
            Function<? super Throwable, ServerSentEvent<T>> errors) {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(events, "events");
        Objects.requireNonNull(errors, "errors");
        return Flux.defer(() -> {
            var finished = Sinks.<Void>empty();
            var values = source.map(events)
                .onErrorResume(error -> Flux.just(errors.apply(error)))
                .doFinally(signal -> finished.tryEmitEmpty());
            if (properties.heartbeatInterval().isZero()) {
                return values;
            }
            // 心跳位于执行器外，不能刷新模型的空闲超时；慢消费者可丢弃心跳。
            var heartbeats = Flux.interval(properties.heartbeatInterval())
                .onBackpressureDrop()
                .map(tick -> ServerSentEvent.<T>builder().comment(HEARTBEAT_COMMENT).build())
                .takeUntilOther(finished.asMono());
            return values.mergeWith(heartbeats);
        });
    }

}
