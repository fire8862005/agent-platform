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
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.ai.chat.memory.InMemoryChatMemoryRepository;
import org.springframework.ai.document.Document;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.task.SyncTaskExecutor;
import quick.start.boot.agentplatform.core.EvidenceRecord;
import quick.start.boot.agentplatform.core.RetrievalSource;
import quick.start.boot.agentplatform.state.StateUpdate;
import quick.start.boot.agentplatform.state.TaskKey;
import quick.start.boot.agentplatform.state.TaskSnapshot;
import quick.start.boot.agentplatform.state.TaskStateStore;

import static org.assertj.core.api.Assertions.assertThat;

class LegalCaseAgentTest {

    private static final TaskKey OWNER = new TaskKey("law-tenant", "lawyer-1", "case-2026-17");

    private static final String NPC_CIVIL_CODE = "https://flk.npc.gov.cn/law-search/search/flfgDetails?bbbs=ff808081729d1efe01729d50b5c500bf";

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void combinesCaseStateAndRetrievedLawEvidenceThroughTheSameRuntime() throws IOException {
        var caseContext = new LegalCaseAgent.CaseContext("case-2026-17", "Shanghai", "租赁期限届满后的租赁物返还争议", "核对租赁物返还义务");
        var state = new AtomicReference<>(new TaskSnapshot<>(4, caseContext));
        var store = store(state);
        var document = civilCodeArticle733();
        ChatModel model = prompt -> {
            assertThat(prompt.getContents()).contains("case-2026-17", "租赁物返还争议", "承租人应当返还租赁物");
            return new ChatResponse(List.of(new Generation(new AssistantMessage("根据案件状态和检索材料整理如下。"))));
        };
        var agent = new LegalCaseAgent(new LegalCaseAgent.Dependencies(OWNER, store,
                query -> query.text().contains("租赁") ? List.of(document) : List.of(),
                source -> new RetrievalSource("civil-law", source.getMetadata().get("source").toString(),
                        source.getMetadata().get("sourceUrl").toString(), source.getId(),
                        source.getMetadata().get("knowledgeBase").toString(), source.getScore(),
                        Map.of("promulgatedAt", source.getMetadata().get("promulgatedAt"), "effectiveAt",
                                source.getMetadata().get("effectiveAt"), "issuingAuthority",
                                source.getMetadata().get("issuingAuthority")),
                        EvidenceRecord.Status.SUCCEEDED, Instant.now(), 0),
                new SyncTaskExecutor()), model);

        var answer = agent.answer("租赁期限届满后，承租人需要返还什么？");

        assertThat(answer.answer()).isEqualTo("根据案件状态和检索材料整理如下。");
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
        var agent = new LegalCaseAgent(new LegalCaseAgent.Dependencies(OWNER, store(state), query -> List.of(document),
                source -> new RetrievalSource("civil-law", source.getMetadata().get("source").toString(),
                        source.getMetadata().get("sourceUrl").toString(), source.getId(),
                        source.getMetadata().get("knowledgeBase").toString(), source.getScore(),
                        Map.of("promulgatedAt", source.getMetadata().get("promulgatedAt"), "effectiveAt",
                                source.getMetadata().get("effectiveAt"), "issuingAuthority",
                                source.getMetadata().get("issuingAuthority")),
                        EvidenceRecord.Status.SUCCEEDED, Instant.now(), 0),
                new SyncTaskExecutor()), model);

        var answer = agent.answer("把案件工作目标改为分析租赁期限届满后的租赁物返还义务");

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
    void keepsInjectedConversationMemoryIsolatedByConversationId() throws IOException {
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
            return new ChatResponse(List.of(new Generation(new AssistantMessage("继续处理。"))));
        };
        var memory = MessageWindowChatMemory.builder()
            .chatMemoryRepository(new InMemoryChatMemoryRepository())
            .maxMessages(10)
            .build();
        var agent = new LegalCaseAgent(new LegalCaseAgent.Dependencies(OWNER, store(state), query -> List.of(document),
                source -> new RetrievalSource("civil-law", source.getMetadata().get("source").toString(),
                        source.getMetadata().get("sourceUrl").toString(), source.getId(),
                        source.getMetadata().get("knowledgeBase").toString(), source.getScore(),
                        Map.of("promulgatedAt", source.getMetadata().get("promulgatedAt"), "effectiveAt",
                                source.getMetadata().get("effectiveAt"), "issuingAuthority",
                                source.getMetadata().get("issuingAuthority")),
                        EvidenceRecord.Status.SUCCEEDED, Instant.now(), 0),
                new SyncTaskExecutor()), model, memory);

        agent.answer("conversation-a", "first user detail");
        agent.answer("conversation-a", "continue");
        agent.answer("conversation-b", "new conversation");

        assertThat(calls).hasValue(3);
    }

    private Document civilCodeArticle733() throws IOException {
        var law = JSON.readTree(new ClassPathResource("legal/civil-code-article-733.json").getInputStream());
        var metadata = JSON.convertValue(law.get("metadata"), new TypeReference<Map<String, Object>>() {
        });
        return new Document(law.get("chunkId").asString(), law.get("content").asString(), metadata);
    }

    private TaskStateStore<LegalCaseAgent.CaseContext> store(
            AtomicReference<TaskSnapshot<LegalCaseAgent.CaseContext>> snapshot) {
        return new TaskStateStore<>() {
            public TaskSnapshot<LegalCaseAgent.CaseContext> create(TaskKey key,
                    LegalCaseAgent.CaseContext initialState) {
                throw new UnsupportedOperationException();
            }

            public TaskSnapshot<LegalCaseAgent.CaseContext> load(TaskKey key) {
                assertThat(key).isEqualTo(OWNER);
                return snapshot.get();
            }

            public TaskSnapshot<LegalCaseAgent.CaseContext> save(TaskKey key,
                    StateUpdate<LegalCaseAgent.CaseContext> update) {
                assertThat(key).isEqualTo(OWNER);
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
