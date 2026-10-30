package com.example.agentplatform.demo;

import com.example.agentplatform.springai.AgentDefinition;
import com.example.agentplatform.springai.AgentRequest;
import com.example.agentplatform.springai.AgentChatService;
import com.example.agentplatform.springai.AgentChatServiceFactory;
import com.example.agentplatform.springai.EvidencePolicy;
import com.example.agentplatform.web.AgentSseSupport;
import com.example.agentplatform.web.defaultprotocol.AgentSsePayload;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.rag.advisor.RetrievalAugmentationAdvisor;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;

/** RAG 仅绑定到这些入口，不替其他 Agent 安装 Advisor。 */
@RestController
@RequestMapping("/api/examples/rag")
public class RagExamplesController {

    private final AgentChatService agent;

    private final RetrievalAugmentationAdvisor rag;

    private final AgentSseSupport sse;

    public RagExamplesController(AgentChatServiceFactory factory, ChatClient client, EvidencePolicy policy,
            RetrievalAugmentationAdvisor rag, AgentSseSupport sse) {
        this.agent = factory.create(AgentDefinition.builder("rag", client).evidencePolicy(policy).build());
        this.rag = rag;
        this.sse = sse;
    }

    @PostMapping
    public AgentChatService.Answer answer(@RequestBody AgentQuestion question) {
        return agent
            .answer(AgentRequest.builder(question.message()).configure(request -> request.advisors(rag)).build());
    }

    @PostMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<AgentSsePayload>> stream(@RequestBody AgentQuestion question) {
        return sse.adapt(agent.answerStream(
                AgentRequest.builder(question.message()).configure(request -> request.advisors(rag)).build()));
    }

}
