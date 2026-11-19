package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.springai.AgentRequest;
import quick.start.boot.agentplatform.springai.AgentClient;
import quick.start.boot.agentplatform.web.AgentPublicAnswer;
import quick.start.boot.agentplatform.web.defaultprotocol.AgentSsePayload;
import quick.start.boot.agentplatform.web.AgentSseSupport;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import reactor.core.publisher.Flux;

@RestController
@RequestMapping(AgentApiPaths.BASE)
public class AgentChatController {

    private final AgentClient agent;

    private final AgentSseSupport sse;

    public AgentChatController(AgentClient agent, AgentSseSupport sse) {
        this.agent = agent;
        this.sse = sse;
    }

    @PostMapping
    public AgentPublicAnswer answer(@RequestBody Question question) {
        return AgentPublicAnswer.from(agent.answer(AgentRequest.of(question.message())));
    }

    @PostMapping(value = AgentApiPaths.STREAM, produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<AgentSsePayload>> stream(@RequestBody Question question) {
        return sse.adapt(agent.answerStream(AgentRequest.of(question.message())));
    }

    public record Question(String message) {
    }

}
