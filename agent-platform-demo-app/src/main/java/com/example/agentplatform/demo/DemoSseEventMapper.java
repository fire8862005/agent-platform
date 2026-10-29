package com.example.agentplatform.demo;

import com.example.agentplatform.core.EvidenceRecord;
import com.example.agentplatform.springai.AgentExecutionException;
import com.example.agentplatform.springai.AgentStreamEvent;
import com.example.agentplatform.web.AgentSseEventMapper;
import java.util.List;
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
            case AgentStreamEvent.Complete complete ->
                ServerSentEvent.builder(new BusinessEvent(complete.executionId(), complete.result()))
                    .event(DemoSseEventNames.FINISHED)
                    .build();
        };
    }

    @Override
    public ServerSentEvent<BusinessEvent> mapError(Throwable error, String executionId) {
        var failure = error instanceof AgentExecutionException executionError ? executionError : null;
        return ServerSentEvent
            .builder(new BusinessEvent(failure == null ? executionId : failure.executionId(),
                    new BusinessFailure(DemoSseMessages.EXECUTION_FAILED,
                            failure == null ? List.of() : failure.evidence())))
            .event(DemoSseEventNames.PROBLEM)
            .build();
    }

    public record BusinessEvent(String requestId, Object value) {
    }

    public record BusinessFailure(String notice, List<EvidenceRecord> evidence) {
    }

}
