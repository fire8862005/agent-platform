package com.example.repair;

import java.time.*;
import java.util.*;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.*;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.document.Document;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import quick.start.boot.agentplatform.conversation.*;
import quick.start.boot.agentplatform.springai.*;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import quick.start.boot.agentplatform.state.*;
import quick.start.boot.agentplatform.state.operation.*;
import reactor.core.publisher.Flux;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.*;

class RepairAssistantTest {

    private final TaskKey owner = new TaskKey("corp", "alice", "task-a");

    private final DriverManagerDataSource db = new DriverManagerDataSource(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");

    private final Queue<AssistantMessage> replies = new ArrayDeque<>();

    private final List<String> prompts = new ArrayList<>();

    private final List<String> sent = new ArrayList<>();

    private final List<String> lookedUp = new ArrayList<>();

    private boolean authorized = true;

    private List<Document> manuals = List.of(new Document("manual", "联系桌面服务台", Map.of("internal", "secret")));

    private final JdbcConversationHistoryStore history;

    RepairAssistantTest() {
        new ResourceDatabasePopulator(new ClassPathResource("task-state-schema.sql"),
                new ClassPathResource("agent-conversation-schema.sql"))
            .execute(db);
        history = new JdbcConversationHistoryStore(db);
    }

    private RepairAssistant assistant() {
        var json = new ObjectMapper();
        var props = new AgentProperties(2000, 32000, "", Duration.ofSeconds(10), Duration.ofSeconds(5),
                Duration.ofSeconds(5));
        var factory = new AgentClientFactory(
                new AgentRequestExecutor(x -> List.of(), json, props, ObservationRegistry.NOOP), props);
        ChatModel model = new ChatModel() {
            public ChatResponse call(Prompt prompt) {
                prompts.add(prompt.getContents());
                return new ChatResponse(List.of(new Generation(replies.remove())));
            }

            public Flux<ChatResponse> stream(Prompt prompt) {
                return Flux.defer(() -> Flux.just(call(prompt)));
            }
        };
        OperationGateway<Repair.Details> gateway = OperationGateway.of(cmd -> {
            sent.add(cmd.operationKey());
            throw new IllegalStateException("internal timeout");
        }, key -> {
            lookedUp.add(key);
            return new OperationReceipt(OperationReceipt.Status.SUCCEEDED, "IT-123");
        });
        var service = new Repair(new JdbcTaskStateStore<>(new JdbcTemplate(db), json, Repair.State.class),
                (key, device) -> authorized && key.subject().equals("alice") && device.equals("pc"), gateway,
                Clock.fixed(Instant.parse("2026-12-12T00:00:00Z"), ZoneOffset.UTC));
        return new RepairAssistant(factory, model, service, new JdbcConversationHistoryStore(db), (caller, query) -> {
            assertThat(caller.tenantId()).isEqualTo("corp");
            assertThat(caller.subjectId()).isEqualTo("alice");
            return manuals;
        }, docs -> docs.stream().filter(d -> !d.getText().isBlank()).toList());
    }

    private void tool(String name, String args) {
        replies.add(AssistantMessage.builder()
            .content("")
            .toolCalls(List.of(new AssistantMessage.ToolCall(UUID.randomUUID().toString(), "function", name, args)))
            .build());
        replies.add(new AssistantMessage("请核对报修信息"));
    }

    private Repair.Progress draft(RepairAssistant app) {
        app.open(owner, "chat", "pc");
        tool("amend_repair", "{\"issue\":\"黑屏\"}");
        app.chat(owner, "chat", UUID.randomUUID(), "黑屏");
        tool("amend_repair", "{\"location\":\"A1\",\"visit\":\"2026-12-15T08:00:00Z\"}");
        return app.chat(owner, "chat", UUID.randomUUID(), "A1 2026-12-15T08:00:00Z").progress();
    }

    @Test
    void changesInvalidateApprovalAndTimeoutNeverReplays() {
        var app = assistant();
        var draft = draft(app);
        assertThat(draft.details().issue()).isEqualTo("黑屏");
        var approved = app.confirm(owner, draft.version());
        tool("amend_repair", "{\"location\":\"B2\"}");
        var changed = app.chat(owner, "chat", UUID.randomUUID(), "改到B2").progress();
        assertThat(changed.phase()).isEqualTo(TaskOperation.Phase.PROPOSED);
        assertThat(changed.details().location()).isEqualTo("B2");
        assertThatThrownBy(() -> app.confirm(owner, approved.version())).isInstanceOf(RuntimeException.class);
        app.confirm(owner, changed.version());
        tool("submit_repair", "{}");
        var result = app.chat(owner, "chat", UUID.randomUUID(), "提交");
        assertThat(result.progress().phase()).isEqualTo(TaskOperation.Phase.UNCERTAIN);
        assertThat(result.progress().ticket()).isNull();
        assertThat(assistant().progress(owner).ticket()).isEqualTo("IT-123");
        assertThat(assistant().progress(owner).phase()).isEqualTo(TaskOperation.Phase.SUCCEEDED);
        assertThat(sent).hasSize(1);
        assertThat(lookedUp).isEqualTo(sent);
    }

    @Test
    void scopeSurvivesReconstructionWithoutSharingAnotherTaskOrRevokedDevice() {
        var app = assistant();
        assertThatThrownBy(() -> app.open(owner, "chat", "other")).isInstanceOf(SecurityException.class);
        app.open(owner, "chat", "pc");
        var other = new TaskKey("corp", "alice", "task-b");
        app.open(other, "chat", "pc");
        replies.add(new AssistantMessage("请提供故障描述"));
        var id = UUID.randomUUID();
        app.chat(owner, "chat", id, "only-task-a");
        replies.add(new AssistantMessage("请提供故障描述"));
        assistant().chat(other, "chat", UUID.randomUUID(), "查询");
        assertThat(prompts.getLast()).doesNotContain("only-task-a");
        replies.add(new AssistantMessage("请提供故障描述"));
        assistant().chat(owner, "chat", UUID.randomUUID(), "继续");
        assertThat(prompts.getLast()).contains("only-task-a");
        assertThatThrownBy(() -> app.chat(owner, "chat", id, "重试"))
            .isInstanceOf(ConversationHistoryStore.Conflict.class);
        assertThat(prompts).hasSize(3);
        authorized = false;
        assertThatThrownBy(() -> app.progress(owner)).isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> app.chat(owner, "chat", UUID.randomUUID(), "查询"))
            .isInstanceOf(SecurityException.class);
    }

    @Test
    void onlyApprovedGuidanceCanReachCompleteOrHistory() {
        var app = assistant();
        app.open(owner, "chat", "pc");
        replies.add(new AssistantMessage("已创建 secret-123"));
        var denied = app.stream(owner, "chat", UUID.randomUUID(), "进度").collectList().block(Duration.ofSeconds(8));
        assertThat(denied.getLast().event()).isEqualTo("error");
        assertThat(denied.toString()).doesNotContain("secret-123");
        replies.add(new AssistantMessage("请提供地点"));
        var stream = app.stream(owner, "chat", UUID.randomUUID(), "下一步");
        var complete = stream.blockLast(Duration.ofSeconds(8));
        assertThat(complete.event()).isEqualTo("complete");
        assertThat(complete.data()).isInstanceOf(RepairAssistant.Reply.class);
        assertThat(stream.blockLast(Duration.ofSeconds(8)).event()).isEqualTo("error");
        assertThat(prompts).hasSize(2);
        assertThat(history.recent(RepairAssistant.key(owner, "chat"), 10).turns()).extracting("answer")
            .containsExactly("请提供地点");
    }

    @Test
    void incompleteOrPastVisitCannotBeApproved() {
        var app = assistant();
        app.open(owner, "chat", "pc");
        var initial = app.progress(owner);
        assertThatThrownBy(() -> app.confirm(owner, initial.version())).hasMessageContaining("请补齐");
        tool("amend_repair", """
                {"issue":"黑屏","location":"A1","visit":"2026-12-11T00:00:00Z"}
                """);
        var past = app.chat(owner, "chat", UUID.randomUUID(), "昨天").progress();
        assertThatThrownBy(() -> app.confirm(owner, past.version())).hasMessageContaining("预约时间");
        assertThat(sent).isEmpty();
    }

    @Test
    void modelCannotSupplyApprovalOrChooseVersion() {
        var app = assistant();
        var draft = draft(app);
        tool("submit_repair", "{}");
        assertThatThrownBy(() -> app.chat(owner, "chat", UUID.randomUUID(), "绕过确认"))
            .hasRootCauseMessage("operation must be confirmed");
        replies.clear();
        var approved = app.confirm(owner, draft.version());
        tool("submit_repair", "{\"version\":1}");
        assertThatThrownBy(() -> app.chat(owner, "chat", UUID.randomUUID(), "指定版本")).hasRootCauseMessage("expected {}");
        assertThat(app.progress(owner)).isEqualTo(approved);
        assertThat(sent).isEmpty();
    }

    @Test
    void staleAndBlankPatchesDoNotReplaceNewDetails() {
        var details = new Repair.Details("pc", "黑屏", "A1", null);
        var state = new Repair.State(TaskOperation.proposed(details));
        var stale = new TaskSnapshot<>(1, state);
        var latest = new TaskSnapshot<>(2, state);
        var change = new Repair.Amendment("白屏", null, null);
        assertThat(Repair.amend(stale, latest, change)).isInstanceOf(TaskStatePatchResolution.Conflict.class);
        assertThat(Repair.amend(latest, latest, new Repair.Amendment(" ", null, null)))
            .isInstanceOf(TaskStatePatchResolution.ClarificationRequired.class);
    }

    @Test
    void ambiguousOrMalformedAnswersNeverEnterHistory() {
        var app = assistant();
        app.open(owner, "chat", "pc");
        for (String json : List.of("{\"status\":\"NO_EVIDENCE\",\"status\":\"GROUNDED\",\"answer\":\"联系[1]\"}",
                "{\"status\":\"NO_EVIDENCE\",\"answer\":\"联系[1]\"}", "{\"status\":\"OTHER\",\"answer\":\"联系[1]\"}",
                "null")) {
            replies.add(new AssistantMessage(json));
            assertThatThrownBy(() -> app.ask(owner, "chat", UUID.randomUUID(), "规范"))
                .isInstanceOfAny(IllegalArgumentException.class, tools.jackson.core.JacksonException.class);
        }
        assertThat(history.recent(RepairAssistant.key(owner, "chat"), 10).turns()).isEmpty();
    }

    @Test
    void qaPersistsOnlyVerifiedBodyAndReturnsOnlyCitedPublicIds() {
        var app = assistant();
        app.open(owner, "chat", "pc");
        replies.add(new AssistantMessage("{\"status\":\"GROUNDED\",\"answer\":\"联系服务台[1]\"}"));
        var answer = app.ask(owner, "chat", UUID.randomUUID(), "规范");
        assertThat(answer.sources()).containsExactly("manual");
        replies.add(new AssistantMessage("{\"status\":\"NO_EVIDENCE\",\"answer\":\"\"}"));
        assertThat(app.ask(owner, "chat", UUID.randomUUID(), "其他").status()).isEqualTo("NO_EVIDENCE");
        for (String text : List.of("缺引用", "非法[2]", "部分[1][3]")) {
            replies.add(new AssistantMessage("{\"status\":\"GROUNDED\",\"answer\":\"" + text + "\"}"));
            assertThatThrownBy(() -> app.ask(owner, "chat", UUID.randomUUID(), "规范"))
                .isInstanceOf(IllegalArgumentException.class);
        }
        manuals = List.of();
        assertThat(app.ask(owner, "chat", UUID.randomUUID(), "空").status()).isEqualTo("NO_EVIDENCE");
        manuals = List.of(new Document(" "));
        assertThat(app.ask(owner, "chat", UUID.randomUUID(), "过滤").status()).isEqualTo("NO_EVIDENCE");
        assertThat(prompts).hasSize(5);
        assertThat(history.recent(RepairAssistant.key(owner, "chat"), 10).turns()).extracting("answer")
            .containsExactly("联系服务台[1]");
    }

}
