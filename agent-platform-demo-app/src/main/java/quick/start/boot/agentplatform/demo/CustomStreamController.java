package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.springai.AgentRequest;
import quick.start.boot.agentplatform.springai.AgentClient;
import quick.start.boot.agentplatform.web.AgentSseSupport;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;

@RestController
public class CustomStreamController {

    private final AgentClient agent;

    private final AgentSseSupport sse;

    private final DemoSseEventMapper mapper;

    public CustomStreamController(AgentClient agent, AgentSseSupport sse, DemoSseEventMapper mapper) {
        this.agent = agent;
        this.sse = sse;
        this.mapper = mapper;
    }

    @PostMapping(value = "/api/examples/text/custom-stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<DemoSseEventMapper.BusinessEvent>> stream(@RequestBody AgentQuestion question) {
        return sse.adapt(agent.answerStream(
                AgentRequest.builder(question.message()).toolContext(question.toolContext()).build()), mapper);
    }

}
