package quick.start.boot.mdsassistant;

import java.net.URI;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.document.Document;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import quick.start.boot.agentplatform.springai.rag.ResilientDocumentPostProcessor;
import quick.start.boot.agentplatform.web.defaultprotocol.AgentSsePayload;
import reactor.test.StepVerifier;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class MdsKnowledgeWebTest {

    @TempDir
    Path tempDir;

    private static final String CONVERSATION_ID = "00000000-0000-4000-8000-000000000011";

    @Test
    void deliversGroundedKnowledgeOverSsePersistsHistoryAndAuditsSuccess() throws Exception {
        var store = conversationStore("grounded");
        var audits = new ArrayList<MdsQueryAudit>();
        var seenReader = new AtomicReference<MdsKnowledgeRetriever.Reader>();
        var queries = mock(MdsQueries.class);
        var doc = Document.builder()
            .id("chunk-eqp-1")
            .text("[Equipment > 异常处理]\n机台状态异常时禁止进账，返回 EQP-ERR-01。")
            .score(0.95)
            .metadata(Map.of("source", "mes-sdd-v2.4", "headingPath", "Equipment > 异常处理"))
            .build();
        ChatModel model = prompt -> new ChatResponse(List
            .of(new Generation(new AssistantMessage(MdsKnowledgeQaTest.grounded("机台状态异常时禁止进账，返回 EQP-ERR-01 [1]。")))));
        var qa = MdsKnowledgeQa.create(MdsKnowledgeQaTest.testFactory(), model, (reader, q) -> {
            seenReader.set(reader);
            return List.of(doc);
        }, null, 8192);
        var business = new MdsBusinessQuery(queries, (catalog, message, history) -> {
            assertThat(catalog).contains("knowledge.qa");
            return new MdsBusinessQuery.Proposal(MdsBusinessQuery.Intent.KNOWLEDGE_QA, "knowledge.qa", Map.of(),
                    MdsBusinessQuery.Scope.NONE, null, null);
        }, qa);
        var web = web(business, audits, store);
        var alice = user("https://maxkey.example/issuer", "subject-alice");

        List<ServerSentEvent<?>> events = new ArrayList<>();
        StepVerifier
            .create(web.chat(alice, new MockHttpSession(), new MdsWeb.Chat("Equipment 异常处理规则是什么？", CONVERSATION_ID)))
            .recordWith(() -> events)
            .expectNextCount(3)
            .verifyComplete();

        assertThat(events).extracting(ServerSentEvent::event).containsExactly("start", "mds-result", "complete");
        var result = (MdsWeb.QueryResult) events.get(1).data();
        assertThat(result.capability()).isEqualTo("knowledge.qa");
        assertThat(result.total()).isEqualTo(1);
        var complete = (AgentSsePayload) events.get(2).data();
        assertThat(complete.result().answer()).contains("[1]");
        assertThat(seenReader.get())
            .isEqualTo(new MdsKnowledgeRetriever.Reader("https://maxkey.example/issuer", "subject-alice"));
        assertThat(store.history(new JdbcMdsConversationStore.Owner("https://maxkey.example/issuer", "subject-alice"),
                CONVERSATION_ID))
            .hasSize(1);
        assertThat(audits).singleElement().satisfies(audit -> {
            assertThat(audit.outcome()).isEqualTo(MdsQueryAudit.Outcome.SUCCEEDED);
            assertThat(audit.intent()).isEqualTo("KNOWLEDGE_QA");
            assertThat(audit.capability()).isEqualTo("knowledge.qa");
        });
        verifyNoInteractions(queries);
    }

    @Test
    void refusesWithoutCallingModelOverSseSkipsHistoryAndAuditsRejected() throws Exception {
        var store = conversationStore("refused");
        var audits = new ArrayList<MdsQueryAudit>();
        var calls = new AtomicInteger();
        var lowDoc = Document.builder().id("low").text("无关内容").score(0.1).build();
        ChatModel model = prompt -> {
            calls.incrementAndGet();
            return new ChatResponse(List.of(new Generation(new AssistantMessage(MdsKnowledgeQaTest.grounded("不应生成")))));
        };
        var postProcessor = ResilientDocumentPostProcessor.builder().minScore(0.7).maxDocuments(5).build();
        var qa = MdsKnowledgeQa.create(MdsKnowledgeQaTest.testFactory(), model, (reader, q) -> List.of(lowDoc),
                postProcessor, 8192);
        var business = new MdsBusinessQuery(mock(MdsQueries.class),
                (catalog, message, history) -> new MdsBusinessQuery.Proposal(MdsBusinessQuery.Intent.KNOWLEDGE_QA,
                        "knowledge.qa", Map.of(), MdsBusinessQuery.Scope.NONE, null, null),
                qa);
        var web = web(business, audits, store);
        var alice = user("https://maxkey.example/issuer", "subject-alice");

        List<ServerSentEvent<?>> events = new ArrayList<>();
        StepVerifier.create(web.chat(alice, new MockHttpSession(), new MdsWeb.Chat("文档未提及的薪资制度", CONVERSATION_ID)))
            .recordWith(() -> events)
            .expectNextCount(2)
            .verifyComplete();

        assertThat(calls).hasValue(0);
        assertThat(events).extracting(ServerSentEvent::event).containsExactly("start", "mds-notice");
        var notice = (AgentSsePayload) events.get(1).data();
        assertThat(notice.code()).isEqualTo(MdsKnowledgeQa.NO_EVIDENCE_CODE);
        assertThat(store.history(new JdbcMdsConversationStore.Owner("https://maxkey.example/issuer", "subject-alice"),
                CONVERSATION_ID))
            .isEmpty();
        assertThat(audits).singleElement().satisfies(audit -> {
            assertThat(audit.outcome()).isEqualTo(MdsQueryAudit.Outcome.REJECTED);
            assertThat(audit.errorCode()).isEqualTo(MdsKnowledgeQa.NO_EVIDENCE_CODE);
        });
    }

    @Test
    void emitsErrorWithoutPersistingHistoryWhenKnowledgeAnswerFailsCitationVerification() throws Exception {
        var store = conversationStore("invalid-citation");
        var audits = new ArrayList<MdsQueryAudit>();
        var doc = Document.builder()
            .id("chunk-1")
            .text("[Capability > 异常处理]\n能力组为空时拒绝绑定。")
            .score(0.9)
            .metadata(Map.of("source", "mes-sdd", "headingPath", "Capability > 异常处理"))
            .build();
        ChatModel model = prompt -> new ChatResponse(
                List.of(new Generation(new AssistantMessage(MdsKnowledgeQaTest.grounded("能力组为空时拒绝绑定 [1][9]。")))));
        var qa = MdsKnowledgeQa.create(MdsKnowledgeQaTest.testFactory(), model, (reader, q) -> List.of(doc), null,
                8192);
        var business = new MdsBusinessQuery(mock(MdsQueries.class),
                (catalog, message, history) -> new MdsBusinessQuery.Proposal(MdsBusinessQuery.Intent.KNOWLEDGE_QA,
                        "knowledge.qa", Map.of(), MdsBusinessQuery.Scope.NONE, null, null),
                qa);
        var web = web(business, audits, store);
        var alice = user("https://maxkey.example/issuer", "subject-alice");

        List<ServerSentEvent<?>> events = new ArrayList<>();
        StepVerifier.create(web.chat(alice, new MockHttpSession(), new MdsWeb.Chat("Capability 异常处理", CONVERSATION_ID)))
            .recordWith(() -> events)
            .expectNextCount(2)
            .verifyComplete();

        assertThat(events).extracting(ServerSentEvent::event).containsExactly("start", "error");
        var err = (AgentSsePayload) events.get(1).data();
        assertThat(err.code()).isEqualTo("KNOWLEDGE_CITATION_INVALID");
        assertThat(store.history(new JdbcMdsConversationStore.Owner("https://maxkey.example/issuer", "subject-alice"),
                CONVERSATION_ID))
            .isEmpty();
        assertThat(audits).singleElement().satisfies(audit -> {
            assertThat(audit.outcome()).isEqualTo(MdsQueryAudit.Outcome.FAILED);
            assertThat(audit.errorCode()).isEqualTo("KNOWLEDGE_CITATION_INVALID");
        });
    }

    private JdbcMdsConversationStore conversationStore(String name) {
        return new JdbcMdsConversationStore(
                new DriverManagerDataSource("jdbc:h2:file:" + tempDir.resolve(name).toAbsolutePath(), "sa", ""),
                Duration.ofDays(90), Clock.systemUTC());
    }

    private static MdsWeb web(MdsBusinessQuery business, List<MdsQueryAudit> audits, JdbcMdsConversationStore store) {
        var sessions = mock(MdsSessions.class);
        when(sessions.username(any())).thenReturn("MDS_USER");
        return new MdsWeb(sessions, business, URI.create("http://localhost:3000"),
                URI.create("http://localhost:8096/logout"), audits::add, MdsQueryMetrics.NOOP, store);
    }

    private static OidcUser user(String issuer, String subject) throws Exception {
        var user = mock(OidcUser.class);
        when(user.getIssuer()).thenReturn(URI.create(issuer).toURL());
        when(user.getSubject()).thenReturn(subject);
        return user;
    }

    @Test
    void modelDeclaredInsufficientEvidenceDoesNotCreateSuccessfulHistory() throws Exception {
        var store = conversationStore("model-refusal");
        var audits = new ArrayList<MdsQueryAudit>();
        var doc = Document.builder()
            .id("generic-title")
            .text("解决方案设计说明书")
            .score(0.9)
            .metadata(Map.of("source", "mes-sdd", "headingPath", ""))
            .build();
        ChatModel model = prompt -> new ChatResponse(
                List.of(new Generation(new AssistantMessage("{\"status\":\"NO_EVIDENCE\",\"answer\":\"\"}"))));
        var qa = MdsKnowledgeQa.create(MdsKnowledgeQaTest.testFactory(), model, (reader, question) -> List.of(doc),
                null, 8192);
        var business = new MdsBusinessQuery(mock(MdsQueries.class),
                (catalog, message, history) -> new MdsBusinessQuery.Proposal(MdsBusinessQuery.Intent.KNOWLEDGE_QA,
                        "knowledge.qa", Map.of(), MdsBusinessQuery.Scope.NONE, null, null),
                qa);
        var web = web(business, audits, store);
        var alice = user("https://maxkey.example/issuer", "subject-alice");
        var events = new ArrayList<ServerSentEvent<?>>();
        StepVerifier
            .create(web.chat(alice, new MockHttpSession(), new MdsWeb.Chat("员工年假天数和差旅报销标准是什么？", CONVERSATION_ID)))
            .recordWith(() -> events)
            .expectNextCount(2)
            .verifyComplete();
        assertThat(events).extracting(ServerSentEvent::event).containsExactly("start", "mds-notice");
        assertThat(((AgentSsePayload) events.get(1).data()).code()).isEqualTo(MdsKnowledgeQa.NO_EVIDENCE_CODE);
        assertThat(store.history(new JdbcMdsConversationStore.Owner("https://maxkey.example/issuer", "subject-alice"),
                CONVERSATION_ID))
            .isEmpty();
        assertThat(audits).singleElement().satisfies(audit -> {
            assertThat(audit.outcome()).isEqualTo(MdsQueryAudit.Outcome.REJECTED);
            assertThat(audit.errorCode()).isEqualTo(MdsKnowledgeQa.NO_EVIDENCE_CODE);
        });
    }

}
