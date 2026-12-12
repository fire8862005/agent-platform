package com.example.repair;

import java.util.*;
import java.util.function.UnaryOperator;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.document.Document;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.http.codec.ServerSentEvent;
import quick.start.boot.agentplatform.springai.context.*;
import quick.start.boot.agentplatform.springai.tool.GuardedToolCallback;
import quick.start.boot.agentplatform.web.*;
import quick.start.boot.agentplatform.web.config.AgentSseProperties;
import quick.start.boot.agentplatform.web.defaultprotocol.DefaultAgentSseEventMapper;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;
import tools.jackson.databind.ObjectMapper;
import quick.start.boot.agentplatform.conversation.*;
import quick.start.boot.agentplatform.conversation.ConversationHistoryStore.Key;
import quick.start.boot.agentplatform.springai.*;
import quick.start.boot.agentplatform.springai.rag.AgentRag;
import quick.start.boot.agentplatform.state.*;
import quick.start.boot.agentplatform.state.operation.TaskOperation;
import static com.example.repair.Repair.*;

public final class RepairAssistant {

    public record Reply(String guidance, Progress progress) {
    }

    public record Guidance(String status, String answer, List<String> sources) {
    }

    private final Repair repair;

    private final ConversationHistoryStore history;

    private final TaskAgentSupport<State> tasks;

    private final AgentClient client;

    private final RepairKnowledge knowledge;

    private final ConversationSupport conversations;

    private final AgentSseSupport sse = new AgentSseSupport(new AgentSseProperties(java.time.Duration.ZERO));

    private static final ObjectMapper JSON = new ObjectMapper();

    public RepairAssistant(AgentClientFactory factory, ChatModel model, Repair repair, ConversationHistoryStore history,
            AgentRag.AuthorizedDocumentRetriever manuals, UnaryOperator<List<Document>> filter) {
        this.repair = repair;
        this.history = history;
        conversations = new ConversationSupport(history, 4);
        knowledge = new RepairKnowledge(factory, model, manuals, filter);
        tasks = TaskAgentSupport.of(repair.store, snapshot -> JSON.writeValueAsString(view(snapshot)));
        var amend = TaskStatePatchToolSupport.directTool("amend_repair", "仅修改本轮明确给出的故障、地点和预约时间", """
                {"type":"object","properties":{"issue":{"type":"string"},"location":{"type":"string"},
                "visit":{"type":"string","format":"date-time"}},"additionalProperties":false}
                """, Amendment.class, JSON, tasks.statePatches(State.class, Repair::amend),
                new GuardedToolCallback.Limits(2048, 2048));
        var submit = TaskOperationTool.create("submit_repair", "提交人工确认过的报修单", tasks, repair::submit, Repair::view,
                4096);
        client = factory.builder("repair", model)
            .system("按当前任务协助报修，历史仅供参考。修改调用 amend_repair，人工确认后才能提交。只回复：请提供故障描述、请提供地点、请提供预约时间、请核对报修信息。")
            .options(ToolCallingChatOptions.builder().maxTokens(512))
            .context(ContextBudgetAdvisor.textTokens(8192, 512, 256), tasks.stateSource())
            .apply(ConversationSupport.scoped(history, "repair", 4).history(answer -> Optional.of(guidance(answer))))
            .toolResolver(request -> List.of(amend, submit))
            .build();
    }

    static Key key(TaskKey owner, String chat) {
        return new Key("repair", owner.tenant(), owner.subject(), TaskAgentSupport.historyId(owner, chat));
    }

    public void open(TaskKey owner, String chat, String device) {
        var key = key(owner, chat);
        repair.authorize(owner, device);
        var task = repair.store.create(owner, new State(TaskOperation.proposed(new Details(device, null, null, null))));
        if (!device.equals(view(task).details().device()))
            throw new SecurityException("任务已绑定其他设备");
        history.create(key);
    }

    public Progress confirm(TaskKey owner, long version) {
        repair.current(owner);
        return view(repair.operations.confirm(owner, version));
    }

    public Progress progress(TaskKey owner) {
        repair.current(owner);
        return view(repair.operations.reconcile(owner));
    }

    public Reply chat(TaskKey owner, String chat, UUID turn, String text) {
        repair.current(owner);
        try {
            return reply(owner, client.answer(tasks.persistentRequest(owner, chat, turn, text)));
        }
        catch (AgentExecutionException failure) {
            if (failure.getCause() instanceof ConversationHistoryStore.Conflict conflict)
                throw conflict;
            throw failure;
        }
    }

    private static String guidance(AgentClient.Answer answer) {
        if (answer.evidenceStatus() == AnswerEvidenceStatus.BLOCKED)
            throw new IllegalStateException("blocked");
        return switch (answer.answer()) {
            case "请提供故障描述", "请提供地点", "请提供预约时间", "请核对报修信息" -> answer.answer();
            default -> throw new IllegalArgumentException("无效的报修提示");
        };
    }

    private Reply reply(TaskKey owner, AgentClient.Answer answer) {
        return new Reply(guidance(answer), view(repair.current(owner)));
    }

    public Flux<ServerSentEvent<Object>> stream(TaskKey owner, String chat, UUID turn, String text) {
        var events = Flux.defer(() -> {
            repair.current(owner);
            return client.answerStream(tasks.persistentRequest(owner, chat, turn, text))
                .filter(event -> !(event instanceof AgentStreamEvent.Delta))
                .publishOn(Schedulers.boundedElastic());
        }).subscribeOn(Schedulers.boundedElastic());
        return sse.adapt(events, new AgentSseEventMapper<Object>() {
            private final DefaultAgentSseEventMapper defaults = new DefaultAgentSseEventMapper();

            public ServerSentEvent<Object> map(AgentStreamEvent event) {
                var mapped = defaults.map(event);
                Object data = event instanceof AgentStreamEvent.Complete done ? reply(owner, done.result())
                        : mapped.data();
                return ServerSentEvent.builder(data).event(mapped.event()).build();
            }

            public ServerSentEvent<Object> mapError(Throwable error, String executionId) {
                var mapped = defaults.mapError(error, executionId);
                return ServerSentEvent.<Object>builder(mapped.data()).event(mapped.event()).build();
            }
        });
    }

    public Guidance ask(TaskKey owner, String chat, UUID turn, String text) {
        repair.current(owner);
        var key = key(owner, chat);
        return conversations.execute(key, turn, text,
                snapshot -> knowledge.ask(ConversationSupport.request(key, text, snapshot).build()),
                result -> Optional.of(result.answer()).filter(value -> !value.isBlank()));
    }

}
