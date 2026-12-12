package com.example.onboarding;

import java.time.Duration;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.http.codec.ServerSentEvent;
import quick.start.boot.agentplatform.springai.AgentClient;
import quick.start.boot.agentplatform.springai.AgentClientFactory;
import quick.start.boot.agentplatform.springai.AgentRequest;
import quick.start.boot.agentplatform.web.AgentPublicAnswer;
import quick.start.boot.agentplatform.web.AgentSseSupport;
import quick.start.boot.agentplatform.web.config.AgentSseProperties;
import quick.start.boot.agentplatform.web.defaultprotocol.AgentSsePayload;
import reactor.core.publisher.Flux;

/** G4 外部业务包最小问答样例：仅依赖公开指南入口，不接触任何内部执行细节。 */
final class MinimalQaService {

    private final AgentClient help;

    private final AgentSseSupport sse = new AgentSseSupport(new AgentSseProperties(Duration.ZERO));

    MinimalQaService(AgentClientFactory factory, ChatModel model) {
        this.help = factory.builder("help", model).system("你是帮助助手，请简洁准确地回答用户问题。").build();
    }

    MinimalQaService(AgentClientFactory factory, ChatClient.Builder builder) {
        this.help = factory.builder("help", builder).system("你是帮助助手，请简洁准确地回答用户问题。").build();
    }

    AgentPublicAnswer ask(String question) {
        return AgentPublicAnswer.from(help.answer(AgentRequest.builder(question).build()));
    }

    Flux<ServerSentEvent<AgentSsePayload>> askStream(String question) {
        return sse.adapt(help.answerStream(AgentRequest.builder(question).build()));
    }

}
