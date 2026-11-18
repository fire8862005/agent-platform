package quick.start.boot.agentplatform.web.defaultprotocol;

import quick.start.boot.agentplatform.springai.AgentContentFormat;
import quick.start.boot.agentplatform.springai.AgentStreamEvent;
import quick.start.boot.agentplatform.web.AgentPublicError;
import quick.start.boot.agentplatform.web.AgentSseEventMapper;
import org.springframework.http.codec.ServerSentEvent;

/** 默认 start/delta/complete/error 协议，不公开原始异常或修改执行状态。 */
public final class DefaultAgentSseEventMapper implements AgentSseEventMapper<AgentSsePayload> {

    @Override
    public ServerSentEvent<AgentSsePayload> map(AgentStreamEvent event) {
        return switch (event) {
            case AgentStreamEvent.Start start ->
                ServerSentEvent.builder(new AgentSsePayload(start.executionId(), null, null, AgentSseMessages.STARTED,
                        AgentContentFormat.PLAIN_TEXT, null, null))
                    .event(AgentSseEventNames.START)
                    .build();
            case AgentStreamEvent.Delta delta -> ServerSentEvent
                .builder(new AgentSsePayload(delta.executionId(), delta.text(), null, null, delta.format(), null, null))
                .event(AgentSseEventNames.DELTA)
                .build();
            case AgentStreamEvent.InteractionRequested interaction ->
                ServerSentEvent
                    .builder(
                            new AgentSsePayload(interaction.executionId(), null, null, null, interaction.format(),
                                    new AgentSsePayload.Interaction(interaction.interactionId(), interaction.kind(),
                                            interaction.prompt()),
                                    null))
                    .event(AgentSseEventNames.INTERACTION)
                    .build();
            case AgentStreamEvent.Complete complete ->
                ServerSentEvent.builder(new AgentSsePayload(complete.executionId(), null,
                        new AgentSsePayload.Result(complete.result().answer(), complete.executionId()), null,
                        AgentContentFormat.PLAIN_TEXT, null, null))
                    .event(AgentSseEventNames.COMPLETE)
                    .build();
        };
    }

    @Override
    public ServerSentEvent<AgentSsePayload> mapError(Throwable error, String executionId) {
        return errorEvent(AgentPublicError.from(error, executionId));
    }

    public static ServerSentEvent<AgentSsePayload> errorEvent(AgentPublicError error) {
        return ServerSentEvent
            .builder(new AgentSsePayload(error.executionId(), null, null, error.notice(), AgentContentFormat.PLAIN_TEXT,
                    null, error.code()))
            .event(AgentSseEventNames.ERROR)
            .build();
    }

}
