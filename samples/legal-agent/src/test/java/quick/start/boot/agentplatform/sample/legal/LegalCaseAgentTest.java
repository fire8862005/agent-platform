package quick.start.boot.agentplatform.sample.legal;

import java.time.Instant;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicInteger;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.ai.chat.memory.InMemoryChatMemoryRepository;
import org.springframework.ai.document.Document;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.core.task.SyncTaskExecutor;
import reactor.core.publisher.Flux;
import quick.start.boot.agentplatform.core.EvidenceRecord;
import quick.start.boot.agentplatform.core.RetrievalSource;
import quick.start.boot.agentplatform.state.StateUpdate;
import quick.start.boot.agentplatform.state.TaskKey;
import quick.start.boot.agentplatform.state.TaskSnapshot;
import quick.start.boot.agentplatform.state.TaskStateStore;
import quick.start.boot.agentplatform.state.TaskAgentSupport;
import quick.start.boot.agentplatform.state.JdbcTaskRunStore;
import quick.start.boot.agentplatform.state.TaskRunStatus;
import quick.start.boot.agentplatform.springai.AgentStreamEvent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LegalCaseAgentTest {

    private static final TaskKey OWNER = new TaskKey("law-tenant", "lawyer-1", "case-2026-17");

    private static final String NPC_CIVIL_CODE = "https://flk.npc.gov.cn/law-search/search/flfgDetails?bbbs=ff808081729d1efe01729d50b5c500bf";

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void combinesCaseStateAndRetrievedLawEvidenceThroughTheSameRuntime() throws IOException {
        var caseContext = new LegalCaseAgent.CaseContext("case-2026-17", "Shanghai", "租赁期限届满后的租赁物返还争议", "核对租赁物返还义务");
        var state = new AtomicReference<>(new TaskSnapshot<>(4, caseContext));
        var otherOwner = new TaskKey("law-tenant-b", "lawyer-2", "case-2026-18");
        var otherCase = new LegalCaseAgent.CaseContext("case-2026-18", "Ottawa", "owner-b-private-matter",
                "owner-b-private-objective");
        var store = store(Map.of(OWNER, state, otherOwner, new AtomicReference<>(new TaskSnapshot<>(2, otherCase))));
        var document = civilCodeArticle733();
        var retrievalOwners = new java.util.concurrent.CopyOnWriteArrayList<TaskKey>();
        ChatModel model = prompt -> {
            String contents = prompt.getContents();
            if (contents.contains("case-2026-17"))
                assertThat(contents).contains("租赁物返还争议", "承租人应当返还租赁物")
                    .doesNotContain("owner-b-private-matter", "owner-b-private-objective");
            else
                assertThat(contents).contains("case-2026-18", "owner-b-private-matter", "承租人应当返还租赁物")
                    .doesNotContain("case-2026-17", "first-owner-exclusive", "核对租赁物返还义务");
            return new ChatResponse(List.of(new Generation(new AssistantMessage("根据案件状态和检索材料整理如下。"))));
        };
        var agent = new LegalCaseAgent(new LegalCaseAgent.Dependencies(store, query -> {
            retrievalOwners.add(TaskAgentSupport.ownerFromAdvisorContext(query.context()));
            return query.text().contains("租赁") ? List.of(document) : List.of();
        }, source -> new RetrievalSource("civil-law", source.getMetadata().get("source").toString(),
                source.getMetadata().get("sourceUrl").toString(), source.getId(),
                source.getMetadata().get("knowledgeBase").toString(), source.getScore(),
                Map.of("promulgatedAt", source.getMetadata().get("promulgatedAt"), "effectiveAt",
                        source.getMetadata().get("effectiveAt"), "issuingAuthority",
                        source.getMetadata().get("issuingAuthority")),
                EvidenceRecord.Status.SUCCEEDED, Instant.now(), 0), new SyncTaskExecutor()), model);

        var answer = agent.answer(OWNER, "first-owner-exclusive 租赁期限届满后，承租人需要返还什么？");
        var otherAnswer = agent.answer(otherOwner, "owner-b-private-query 租赁期限届满后，承租人需要返还什么？");

        assertThat(answer.answer()).isEqualTo("根据案件状态和检索材料整理如下。");
        assertThat(otherAnswer.answer()).isEqualTo("根据案件状态和检索材料整理如下。");
        assertThat(retrievalOwners).containsExactly(OWNER, otherOwner);
        assertThat(answer.evidence()).singleElement().satisfies(evidence -> {
            assertThat(evidence).isInstanceOf(RetrievalSource.class);
            var source = (RetrievalSource) evidence;
            assertThat(source.sourceId()).isEqualTo("民法典第七百三十三条");
            assertThat(source.documentId()).isEqualTo(NPC_CIVIL_CODE);
            assertThat(source.chunkId()).isEqualTo("civil-code#733");
            assertThat(source.metadata()).containsEntry("promulgatedAt", "2020-05-28")
                .containsEntry("effectiveAt", "2021-01-01")
                .containsEntry("issuingAuthority", "全国人民代表大会");
        });
    }

    @Test
    void updatesOnlyTheCaseObjectiveAndRefreshesItAlongsideRetrievedLawEvidence() throws IOException {
        var initial = new LegalCaseAgent.CaseContext("case-2026-17", "Shanghai", "租赁期限届满后的租赁物返还争议", "核对租赁物返还义务");
        var state = new AtomicReference<>(new TaskSnapshot<>(4, initial));
        var document = civilCodeArticle733();
        var calls = new AtomicInteger();
        ChatModel model = prompt -> {
            if (calls.getAndIncrement() == 0) {
                assertThat(prompt.getContents()).contains("核对租赁物返还义务", document.getText());
                return new ChatResponse(List.of(new Generation(AssistantMessage.builder()
                    .content("")
                    .toolCalls(List.of(new AssistantMessage.ToolCall("patch-objective", "function",
                            LegalCasePatchTool.NAME, "{\"objective\":\"分析租赁期限届满后的租赁物返还义务\"}")))
                    .build())));
            }
            assertThat(prompt.getContents()).contains("分析租赁期限届满后的租赁物返还义务", document.getText());
            assertThat(prompt.getContents()).doesNotContain("当前案件状态（版本 4）");
            return new ChatResponse(List.of(new Generation(new AssistantMessage("已更新案件工作目标，并结合检索法规继续分析。"))));
        };
        var agent = new LegalCaseAgent(new LegalCaseAgent.Dependencies(store(state), query -> List.of(document),
                source -> new RetrievalSource("civil-law", source.getMetadata().get("source").toString(),
                        source.getMetadata().get("sourceUrl").toString(), source.getId(),
                        source.getMetadata().get("knowledgeBase").toString(), source.getScore(),
                        Map.of("promulgatedAt", source.getMetadata().get("promulgatedAt"), "effectiveAt",
                                source.getMetadata().get("effectiveAt"), "issuingAuthority",
                                source.getMetadata().get("issuingAuthority")),
                        EvidenceRecord.Status.SUCCEEDED, Instant.now(), 0),
                new SyncTaskExecutor()), model);

        var answer = agent.answer(OWNER, "把案件工作目标改为分析租赁期限届满后的租赁物返还义务");

        assertThat(answer.answer()).isEqualTo("已更新案件工作目标，并结合检索法规继续分析。");
        assertThat(state.get().version()).isEqualTo(5);
        assertThat(state.get().state()).isEqualTo(
                new LegalCaseAgent.CaseContext("case-2026-17", "Shanghai", "租赁期限届满后的租赁物返还争议", "分析租赁期限届满后的租赁物返还义务"));
        assertThat(answer.evidence()).anySatisfy(evidence -> {
            assertThat(evidence).isInstanceOf(RetrievalSource.class);
            assertThat(((RetrievalSource) evidence).chunkId()).isEqualTo("civil-code#733");
            assertThat(((RetrievalSource) evidence).documentId()).isEqualTo(NPC_CIVIL_CODE);
        });
        assertThat(calls).hasValue(2);
    }

    @Test
    void streamsLegalAnswerThroughTheRequestScopedAgentPath() throws IOException {
        var initial = new LegalCaseAgent.CaseContext("case-2026-17", "Shanghai", "租赁物返还争议", "核对返还义务");
        var state = new AtomicReference<>(new TaskSnapshot<>(4, initial));
        var document = civilCodeArticle733();
        ChatModel model = new ChatModel() {
            @Override
            public ChatResponse call(org.springframework.ai.chat.prompt.Prompt prompt) {
                return new ChatResponse(List.of(new Generation(new AssistantMessage("法律分析已完成。"))));
            }

            @Override
            public Flux<ChatResponse> stream(org.springframework.ai.chat.prompt.Prompt prompt) {
                return Flux.just(new ChatResponse(List.of(new Generation(new AssistantMessage("法律分析已完成。")))));
            }
        };
        var agent = new LegalCaseAgent(new LegalCaseAgent.Dependencies(store(state), query -> List.of(document),
                source -> new RetrievalSource("civil-law", source.getMetadata().get("source").toString(),
                        source.getMetadata().get("sourceUrl").toString(), source.getId(),
                        source.getMetadata().get("knowledgeBase").toString(), source.getScore(),
                        Map.of("promulgatedAt", source.getMetadata().get("promulgatedAt"), "effectiveAt",
                                source.getMetadata().get("effectiveAt"), "issuingAuthority",
                                source.getMetadata().get("issuingAuthority")),
                        EvidenceRecord.Status.SUCCEEDED, Instant.now(), 0),
                new SyncTaskExecutor()), model);

        var runStore = runStore("legal-stream-run");
        var runFlow = new LegalCaseTaskFlow(runStore, "sample-" + java.util.UUID.randomUUID(),
                java.time.Duration.ofSeconds(30));
        var created = runFlow.create(OWNER, initial.caseId(), "run-created");
        var running = runFlow.begin(OWNER, created, "run-started");
        var waiting = runFlow.requestMaterials(OWNER, running, "materials", "请补充案件材料。", "materials-requested");
        var staleReply = runFlow.analyzeMaterials(OWNER, "stale", "sha256:materials", () -> {
            throw new AssertionError("analysis started without a matching pending interaction");
        });
        assertThatThrownBy(() -> staleReply.blockLast())
            .isInstanceOf(quick.start.boot.agentplatform.state.TaskRunLifecycle.StaleInteractionException.class);
        assertThat(runFlow.load(OWNER)).isEqualTo(waiting);

        var events = runFlow
            .analyzeMaterials(OWNER, "materials", "sha256:materials", () -> agent.streamExecution(OWNER, "分析租赁物返还争议"))
            .collectList()
            .block();

        assertThat(events).hasSize(4);
        assertThat(events.getFirst()).isInstanceOf(AgentStreamEvent.Start.class);
        assertThat(events.get(1)).isInstanceOf(AgentStreamEvent.Delta.class);
        assertThat(events.get(2)).isInstanceOfSatisfying(AgentStreamEvent.Complete.class,
                complete -> assertThat(complete.result().answer()).isEqualTo("法律分析已完成。"));
        var persisted = runFlow.load(OWNER);
        assertThat(persisted.status()).isEqualTo(TaskRunStatus.WAITING_FOR_APPROVAL);
        assertThat(persisted.state().stage()).isEqualTo(LegalCaseTaskFlow.Stage.REVIEW);
        assertThat(persisted.state().materialsReference()).isEqualTo("sha256:materials");
        assertThat(events.getLast()).isInstanceOfSatisfying(AgentStreamEvent.InteractionRequested.class,
                interaction -> assertThat(interaction.interactionId()).isEqualTo(persisted.pendingInteraction().id()));
        var replay = runFlow.eventsAfter(OWNER, waiting.eventCursor(), 1);
        assertThat(replay).extracting("eventType").containsExactly("CASE_MATERIALS_RECEIVED");
        assertThat(runFlow.eventsAfter(OWNER, replay.getFirst().cursor(), 1)).extracting("eventType")
            .containsExactly("CASE_REVIEW_REQUESTED");
    }

    @Test
    void keepsExplicitAndDefaultTaskConversationMemoryIsolated() throws IOException {
        var initial = new LegalCaseAgent.CaseContext("case-2026-17", "Shanghai", "租赁物返还争议", "核对返还义务");
        var state = new AtomicReference<>(new TaskSnapshot<>(4, initial));
        var document = civilCodeArticle733();
        var calls = new AtomicInteger();
        ChatModel model = prompt -> {
            int call = calls.getAndIncrement();
            if (call == 1)
                assertThat(prompt.getContents()).contains("first user detail");
            if (call == 2)
                assertThat(prompt.getContents()).doesNotContain("first user detail");
            if (call == 4)
                assertThat(prompt.getContents()).contains("default user detail");
            return new ChatResponse(List.of(new Generation(new AssistantMessage("继续处理。"))));
        };
        var memory = MessageWindowChatMemory.builder()
            .chatMemoryRepository(new InMemoryChatMemoryRepository())
            .maxMessages(10)
            .build();
        var agent = new LegalCaseAgent(new LegalCaseAgent.Dependencies(store(state), query -> List.of(document),
                source -> new RetrievalSource("civil-law", source.getMetadata().get("source").toString(),
                        source.getMetadata().get("sourceUrl").toString(), source.getId(),
                        source.getMetadata().get("knowledgeBase").toString(), source.getScore(),
                        Map.of("promulgatedAt", source.getMetadata().get("promulgatedAt"), "effectiveAt",
                                source.getMetadata().get("effectiveAt"), "issuingAuthority",
                                source.getMetadata().get("issuingAuthority")),
                        EvidenceRecord.Status.SUCCEEDED, Instant.now(), 0),
                new SyncTaskExecutor()), model, memory);

        agent.answer(OWNER, "conversation-a", "first user detail");
        agent.answer(OWNER, "conversation-a", "continue");
        agent.answer(OWNER, "conversation-b", "new conversation");
        agent.answer(OWNER, "default user detail");
        agent.answer(OWNER, "default continuation");

        assertThat(calls).hasValue(5);
    }

    private JdbcTaskRunStore<LegalCaseTaskFlow.State> runStore(String name) {
        var source = new DriverManagerDataSource("jdbc:h2:mem:" + name + ";DB_CLOSE_DELAY=-1", "sa", "");
        new ResourceDatabasePopulator(new ClassPathResource("task-state-schema.sql")).execute(source);
        return new JdbcTaskRunStore<>(new JdbcTemplate(source), JSON, LegalCaseTaskFlow.State.class);
    }

    private Document civilCodeArticle733() throws IOException {
        var law = JSON.readTree(new ClassPathResource("legal/civil-code-article-733.json").getInputStream());
        var metadata = JSON.convertValue(law.get("metadata"), new TypeReference<Map<String, Object>>() {
        });
        return new Document(law.get("chunkId").asString(), law.get("content").asString(), metadata);
    }

    private TaskStateStore<LegalCaseAgent.CaseContext> store(
            AtomicReference<TaskSnapshot<LegalCaseAgent.CaseContext>> snapshot) {
        return store(Map.of(OWNER, snapshot));
    }

    private TaskStateStore<LegalCaseAgent.CaseContext> store(
            Map<TaskKey, AtomicReference<TaskSnapshot<LegalCaseAgent.CaseContext>>> snapshots) {
        return new TaskStateStore<>() {
            public TaskSnapshot<LegalCaseAgent.CaseContext> create(TaskKey key,
                    LegalCaseAgent.CaseContext initialState) {
                throw new UnsupportedOperationException();
            }

            public TaskSnapshot<LegalCaseAgent.CaseContext> load(TaskKey key) {
                var snapshot = snapshots.get(key);
                assertThat(snapshot).as("state for owner %s", key).isNotNull();
                return snapshot.get();
            }

            public TaskSnapshot<LegalCaseAgent.CaseContext> save(TaskKey key,
                    StateUpdate<LegalCaseAgent.CaseContext> update) {
                var snapshot = snapshots.get(key);
                assertThat(snapshot).as("state for owner %s", key).isNotNull();
                var current = snapshot.get();
                if (current.version() != update.expectedVersion())
                    throw new org.springframework.dao.OptimisticLockingFailureException("stale case state");
                var saved = new TaskSnapshot<>(current.version() + 1, update.state());
                snapshot.set(saved);
                return saved;
            }
        };
    }

}
