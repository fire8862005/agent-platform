package com.example.agentplatform.demo;

import com.example.agentplatform.springai.AgentChatService;
import com.example.agentplatform.springai.AgentExecutionException;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import reactor.core.publisher.Flux;
import com.example.agentplatform.demo.config.DemoWebProperties;

@RestController
@RequestMapping(AgentApiPaths.BASE)
public class AgentChatController {

    private static final String HEARTBEAT_COMMENT = "keep-alive";

    private final AgentChatService agent;

    private final DemoWebProperties properties;

    public AgentChatController(AgentChatService agent, DemoWebProperties properties) {
        this.agent = agent;
        this.properties = properties;
    }

    @PostMapping
    public AgentChatService.Answer answer(@RequestBody Question question) {
        // 演示不接认证；正式应用可从认证主体构造服务端 ToolContext。
        return agent.answer(question.message(), java.util.Map.of());
    }

    @PostMapping(value = AgentApiPaths.STREAM, produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<StreamEvent>> stream(@RequestBody Question question) {
        var events = agent.answerStream(question.message(), java.util.Map.of()).map(chunk -> {
            if (chunk.result() != null) {
                return event(AgentStreamEvent.COMPLETE,
                        new StreamEvent(null, chunk.result(), null, chunk.executionId()));
            }
            if (chunk.text() != null) {
                return event(AgentStreamEvent.DELTA, new StreamEvent(chunk.text(), null, null, chunk.executionId()));
            }
            return event(AgentStreamEvent.START,
                    new StreamEvent(null, null, "正文是模型摘要，最终状态以 complete 为准。", chunk.executionId()));
        })
            .onErrorResume(error -> Flux.just(event(AgentStreamEvent.ERROR, new StreamEvent(null, null,
                    "执行失败或等待模型超时，请稍后重试。",
                    error instanceof AgentExecutionException executionError ? executionError.executionId() : null))));
        // 心跳用于等待模型时检测断连，不参与模型输出超时计时。
        var heartbeat = Flux.interval(properties.heartbeatInterval())
            .map(tick -> ServerSentEvent.<StreamEvent>builder().comment(HEARTBEAT_COMMENT).build());
        return events.publish(shared -> shared.mergeWith(heartbeat.takeUntilOther(shared.ignoreElements())));
    }

    private static ServerSentEvent<StreamEvent> event(AgentStreamEvent name, StreamEvent data) {
        return ServerSentEvent.<StreamEvent>builder(data).event(name.eventName()).build();
    }

    public record StreamEvent(String text, AgentChatService.Answer result, String notice, String executionId) {
    }

    public record Question(String message) {
    }

}
