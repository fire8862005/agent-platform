package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.springai.AgentRequest;
import quick.start.boot.agentplatform.springai.AgentClient;
import quick.start.boot.agentplatform.springai.AgentRuntime;
import quick.start.boot.agentplatform.web.AgentSseSupport;
import quick.start.boot.agentplatform.web.defaultprotocol.AgentSsePayload;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.context.annotation.Profile;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;

/** 对照文本便捷入口与原生托管入口；本例不安装会话记忆。 */
@RestController
@Profile("runtime-examples")
@RequestMapping("/api/examples/runtime")
public class RuntimeExamplesController {

    private final AgentRuntime runtime;

    private final AgentSseSupport sse;

    public RuntimeExamplesController(AgentRuntime runtime, AgentSseSupport sse) {
        this.runtime = runtime;
        this.sse = sse;
    }

    @PostMapping("/{agentId}")
    public AgentClient.Answer answer(@PathVariable String agentId, @RequestBody AgentQuestion question) {
        return runtime.answer(AgentRequest.builder(question.message()).agentId(agentId).build());
    }

    @PostMapping(value = "/{agentId}/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<AgentSsePayload>> stream(@PathVariable String agentId,
            @RequestBody AgentQuestion question) {
        return sse.adapt(runtime.answerStream(AgentRequest.builder(question.message()).agentId(agentId).build()));
    }

    @PostMapping("/{agentId}/native")
    public ChatResponse nativeResponse(@PathVariable String agentId, @RequestBody AgentQuestion question) {
        return runtime.chatResponse(AgentRequest.builder(question.message()).agentId(agentId).build()).chatResponse();
    }

    @PostMapping("/{agentId}/entity")
    public NativeAgentService.Summary entity(@PathVariable String agentId, @RequestBody AgentQuestion question) {
        return runtime.entity(AgentRequest.builder(question.message()).agentId(agentId).build(),
                NativeAgentService.Summary.class);
    }

    @PostMapping(value = "/{agentId}/native/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ChatResponse> nativeStream(@PathVariable String agentId, @RequestBody AgentQuestion question) {
        return runtime.chatResponseStream(AgentRequest.builder(question.message()).agentId(agentId).build())
            .map(response -> response.chatResponse());
    }

    @PostMapping("/{agentId}/lifecycle")
    public AgentClient.Answer lifecycle(@PathVariable String agentId, @RequestBody AgentQuestion question) {
        return runtime.answer(AgentRequest.builder(question.message()).agentId(agentId).build(),
                DemoAnswerLifecycle::new);
    }

    @PostMapping(value = "/{agentId}/lifecycle/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<AgentSsePayload>> lifecycleStream(@PathVariable String agentId,
            @RequestBody AgentQuestion question) {
        return sse.adapt(runtime.answerStream(AgentRequest.builder(question.message()).agentId(agentId).build(),
                DemoAnswerLifecycle::new));
    }

}
