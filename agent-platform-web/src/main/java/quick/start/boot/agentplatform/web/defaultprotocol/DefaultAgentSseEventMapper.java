package quick.start.boot.agentplatform.web.defaultprotocol;

import quick.start.boot.agentplatform.springai.AgentExecutionException;
import quick.start.boot.agentplatform.springai.AgentStreamEvent;
import quick.start.boot.agentplatform.web.AgentSseEventMapper;
import java.util.List;
import org.springframework.http.codec.ServerSentEvent;

/** 默认 start/delta/complete/error 协议，不公开原始异常或修改执行状态。 */
public final class DefaultAgentSseEventMapper implements AgentSseEventMapper<AgentSsePayload> {

    @Override
    public ServerSentEvent<AgentSsePayload> map(AgentStreamEvent event) {
        return switch (event) {
            case AgentStreamEvent.Start start -> ServerSentEvent
                .builder(new AgentSsePayload(start.executionId(), null, null, AgentSseMessages.STARTED, List.of()))
                .event(AgentSseEventNames.START)
                .build();
            case AgentStreamEvent.Delta delta ->
                ServerSentEvent.builder(new AgentSsePayload(delta.executionId(), delta.text(), null, null, List.of()))
                    .event(AgentSseEventNames.DELTA)
                    .build();
            case AgentStreamEvent.Complete complete -> ServerSentEvent
                .builder(new AgentSsePayload(complete.executionId(), null, complete.result(), null, List.of()))
                .event(AgentSseEventNames.COMPLETE)
                .build();
        };
    }

    @Override
    public ServerSentEvent<AgentSsePayload> mapError(Throwable error, String executionId) {
        var failure = error instanceof AgentExecutionException executionError ? executionError : null;
        return ServerSentEvent
            .builder(new AgentSsePayload(failure == null ? executionId : failure.executionId(), null, null,
                    AgentSseMessages.EXECUTION_FAILED, failure == null ? List.of() : failure.evidence()))
            .event(AgentSseEventNames.ERROR)
            .build();
    }

}
