package com.example.agentplatform.demo;

import com.example.agentplatform.springai.AgentChatService;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import reactor.core.publisher.Flux;
import java.time.Duration;

@RestController
@RequestMapping(AgentApiPaths.BASE)
public class AgentChatController {

    private static final Duration HEARTBEAT_INTERVAL = Duration.ofSeconds(2);

    private static final String HEARTBEAT_COMMENT = "keep-alive";

    private final AgentChatService agent;

    public AgentChatController(AgentChatService agent) {
        this.agent = agent;
    }

    @PostMapping
    public AgentChatService.Answer answer(@RequestBody Question question) {
        // 学习应用的服务端演示身份；正式接入时从认证主体取得，不能从模型或请求体认领。
        return agent.answer(question.message(), DemoIdentity.CONTEXT);
    }

    @PostMapping(value = AgentApiPaths.STREAM, produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<StreamEvent>> stream(@RequestBody Question question) {
        var events = agent.answerStream(question.message(), DemoIdentity.CONTEXT)
            .map(chunk -> chunk.result() == null
                    ? event(AgentStreamEvent.DELTA, new StreamEvent(chunk.text(), null, null))
                    : event(AgentStreamEvent.COMPLETE, new StreamEvent(null, chunk.result(), null)))
            .onErrorResume(error -> Flux
                .just(event(AgentStreamEvent.ERROR, new StreamEvent(null, null, "执行失败或等待模型超时，请稍后重试。"))));
        // 心跳用于等待模型时检测断连，不参与模型输出超时计时。
        var heartbeat = Flux.interval(HEARTBEAT_INTERVAL)
            .map(tick -> ServerSentEvent.<StreamEvent>builder().comment(HEARTBEAT_COMMENT).build());
        return Flux.just(event(AgentStreamEvent.START, new StreamEvent(null, null, "正文是模型摘要，最终状态以 complete 为准。")))
            .concatWith(events.publish(shared -> shared.mergeWith(heartbeat.takeUntilOther(shared.ignoreElements()))));
    }

    private static ServerSentEvent<StreamEvent> event(AgentStreamEvent name, StreamEvent data) {
        return ServerSentEvent.<StreamEvent>builder(data).event(name.eventName()).build();
    }

    public record StreamEvent(String text, AgentChatService.Answer result, String notice) {
    }

    public record Question(String message) {
    }

}
