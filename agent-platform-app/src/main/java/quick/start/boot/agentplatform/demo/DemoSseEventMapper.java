package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.springai.AgentExecutionException;
import quick.start.boot.agentplatform.springai.AgentStreamEvent;
import quick.start.boot.agentplatform.web.AgentSseEventMapper;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.stereotype.Component;

/** 业务仅定制事件名和 DTO，继续复用框架的心跳、单次订阅及取消处理。 */
@Component
public class DemoSseEventMapper implements AgentSseEventMapper<DemoSseEventMapper.BusinessEvent> {

    @Override
    public ServerSentEvent<BusinessEvent> map(AgentStreamEvent event) {
        return switch (event) {
            case AgentStreamEvent.Start start ->
                ServerSentEvent.builder(new BusinessEvent(start.executionId(), DemoSseMessages.STARTED))
                    .event(DemoSseEventNames.READY)
                    .build();
            case AgentStreamEvent.Delta delta ->
                ServerSentEvent.builder(new BusinessEvent(delta.executionId(), delta.text()))
                    .event(DemoSseEventNames.CONTENT)
                    .build();
            case AgentStreamEvent.InteractionRequested interaction ->
                ServerSentEvent.builder(new BusinessEvent(interaction.executionId(), interaction.prompt()))
                    .event(DemoSseEventNames.INTERACTION)
                    .build();
            case AgentStreamEvent.Complete complete -> ServerSentEvent
                .builder(new BusinessEvent(complete.executionId(),
                        new BusinessResult(complete.result().answer(), complete.executionId())))
                .event(DemoSseEventNames.FINISHED)
                .build();
        };
    }

    @Override
    public ServerSentEvent<BusinessEvent> mapError(Throwable error, String executionId) {
        var failure = error instanceof AgentExecutionException executionError ? executionError : null;
        return ServerSentEvent
            .builder(new BusinessEvent(failure == null ? executionId : failure.executionId(),
                    new BusinessFailure(DemoSseMessages.EXECUTION_FAILED)))
            .event(DemoSseEventNames.PROBLEM)
            .build();
    }

    public record BusinessEvent(String requestId, Object value) {
    }

    public record BusinessResult(String answer, String executionId) {
    }

    public record BusinessFailure(String notice) {
    }

}
