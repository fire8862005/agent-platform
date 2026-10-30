package com.example.agentplatform.demo;

import com.example.agentplatform.springai.AgentRequest;
import com.example.agentplatform.springai.AgentChatService;
import com.example.agentplatform.web.defaultprotocol.AgentSsePayload;
import com.example.agentplatform.web.AgentSseSupport;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import reactor.core.publisher.Flux;

@RestController
@RequestMapping(AgentApiPaths.BASE)
public class AgentChatController {

    private final AgentChatService agent;

    private final AgentSseSupport sse;

    public AgentChatController(AgentChatService agent, AgentSseSupport sse) {
        this.agent = agent;
        this.sse = sse;
    }

    @PostMapping
    public AgentChatService.Answer answer(@RequestBody AgentQuestion question) {
        // 演示不接认证；正式应用可从认证主体构造服务端 ToolContext。
        return agent.answer(AgentRequest.builder(question.message()).toolContext(question.toolContext()).build());
    }

    @PostMapping(value = AgentApiPaths.STREAM, produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<AgentSsePayload>> stream(@RequestBody AgentQuestion question) {
        return sse.adapt(agent
            .answerStream(AgentRequest.builder(question.message()).toolContext(question.toolContext()).build()));
    }

}
