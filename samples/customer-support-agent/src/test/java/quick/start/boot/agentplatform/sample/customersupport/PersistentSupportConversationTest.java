package quick.start.boot.agentplatform.sample.customersupport;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.reactive.function.server.RouterFunctions;
import org.springframework.web.reactive.function.server.ServerResponse;
import quick.start.boot.agentplatform.conversation.ConversationHistoryStore.Key;
import quick.start.boot.agentplatform.conversation.ConversationSupport;
import quick.start.boot.agentplatform.conversation.JdbcConversationHistoryStore;
import quick.start.boot.agentplatform.springai.AgentRuntime;
import quick.start.boot.agentplatform.springai.InMemoryAgentRegistry;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import quick.start.boot.agentplatform.springai.context.ContextBudgetAdvisor;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;

import static org.assertj.core.api.Assertions.assertThat;

class PersistentSupportConversationTest {

    private static final Key ALICE = new Key("customer-support", "shop", "alice", "chat");

    private DriverManagerDataSource dataSource;

    private JdbcConversationHistoryStore history;

    @BeforeEach
    void setUp() {
        dataSource = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        new ResourceDatabasePopulator(new ClassPathResource("agent-conversation-schema.sql")).execute(dataSource);
        history = new JdbcConversationHistoryStore(dataSource);
    }

    @Test
    void servesPersistentFollowUpOverHttpSseAndCommitsBeforeComplete() {
        var calls = new AtomicInteger();
        var support = support(prompt -> {
            assertThat(prompt.getContents()).contains("14 days").doesNotContain("90 days", "other-policy");
            if (calls.incrementAndGet() == 2) {
                assertThat(prompt.getContents()).contains("First private question", "14 days [1]");
            }
            return Flux.just(CustomerSupportDemo.text("14 days [1]"));
        }, 8192);
        history.create(ALICE);
        assertThat(support.answer(ALICE, UUID.randomUUID(), "First private question").retrievedSources())
            .containsExactly(new CustomerSupportAgent.Source("refund-shop", "Shop refund policy"));
        var turnId = UUID.randomUUID();
        var stream = support.answerStream(ALICE, turnId, "Does that include weekends?").doOnNext(event -> {
            if ("complete".equals(event.event())) {
                var version = history.recent(ALICE, 2).version();
                assertThat(history.find(ALICE, version.generation(), turnId)).isPresent();
            }
        });
        var route = RouterFunctions.route()
            .POST("/support/stream",
                    request -> ServerResponse.ok()
                        .contentType(MediaType.TEXT_EVENT_STREAM)
                        .body(stream, new ParameterizedTypeReference<ServerSentEvent<Object>>() {
                        }))
            .build();
        String wire = WebTestClient.bindToRouterFunction(route)
            .build()
            .post()
            .uri("/support/stream")
            .exchange()
            .expectStatus()
            .isOk()
            .expectHeader()
            .contentTypeCompatibleWith(MediaType.TEXT_EVENT_STREAM)
            .expectBody(String.class)
            .returnResult()
            .getResponseBody();

        assertThat(wire).contains("event:start", "event:delta", "event:complete", "retrievedSources", "refund-shop")
            .doesNotContain("citationIndex", "evidence", "tenantId", "subjectId");
        var reopened = new JdbcConversationHistoryStore(dataSource);
        var observed = reopened.recent(ALICE, 2);
        assertThat(observed.version().revision()).isEqualTo(2);
        assertThat(reopened.history(ALICE, observed.version(), Optional.empty(), 10)).hasSize(2);
        assertThat(calls).hasValue(2);
    }

    @Test
    void isolatesHistoryBetweenSubjectsWithTheSameConversationId() {
        var calls = new AtomicInteger();
        var support = support(prompt -> {
            if (calls.incrementAndGet() == 2) {
                assertThat(prompt.getContents()).doesNotContain("Alice private question");
            }
            return Flux.just(CustomerSupportDemo.text("14 days [1]"));
        }, 8192);
        var bob = new Key(ALICE.namespace(), ALICE.tenant(), "bob", ALICE.conversationId());
        history.create(ALICE);
        history.create(bob);
        support.answer(ALICE, UUID.randomUUID(), "Alice private question");
        support.answer(bob, UUID.randomUUID(), "Bob question");
        assertThat(history.recent(bob, 2).turns()).hasSize(1);
    }

    @Test
    void rejectsInvalidCitationsBeforeHistoryCommitAndSuccessfulCompletion() {
        var support = support(prompt -> Flux.just(CustomerSupportDemo.text("Fabrication [10000]")), 8192);
        var initial = history.create(ALICE);

        var events = support.answerStream(ALICE, UUID.randomUUID(), "Refund?")
            .collectList()
            .block(Duration.ofSeconds(5));

        assertThat(events).extracting(ServerSentEvent::event).contains("error").doesNotContain("complete");
        assertThat(history.recent(ALICE, 1).version()).isEqualTo(initial);
    }

    @Test
    void rejectsEmptyAuthorizedRetrievalBeforeCallingModel() {
        var calls = new AtomicInteger();
        var support = support(prompt -> {
            calls.incrementAndGet();
            return Flux.just(CustomerSupportDemo.text("14 days [1]"));
        }, 8192);
        var denied = new Key(ALICE.namespace(), "no-policy-tenant", ALICE.subject(), ALICE.conversationId());
        var initial = history.create(denied);

        var events = support.answerStream(denied, UUID.randomUUID(), "Refund?")
            .collectList()
            .block(Duration.ofSeconds(5));

        assertThat(events).extracting(ServerSentEvent::event).contains("error").doesNotContain("complete");
        assertThat(calls).hasValue(0);
        assertThat(history.recent(denied, 1).version()).isEqualTo(initial);
    }

    @Test
    void doesNotCommitCancelledStreams() {
        var support = support(prompt -> Flux.concat(Flux.just(CustomerSupportDemo.text("Partial")), Flux.never()),
                8192);
        var initial = history.create(ALICE);
        StepVerifier.create(support.answerStream(ALICE, UUID.randomUUID(), "Refund?"))
            .expectNextMatches(event -> "start".equals(event.event()))
            .expectNextMatches(event -> "delta".equals(event.event()))
            .thenCancel()
            .verify(Duration.ofSeconds(5));
        assertThat(history.recent(ALICE, 1).version()).isEqualTo(initial);
    }

    @Test
    void reportsConcurrentCommitAsSseErrorWithoutCompletingTheStaleTurn() {
        var initial = history.create(ALICE);
        var turnId = UUID.randomUUID();
        var support = support(prompt -> {
            history.append(ALICE, initial, UUID.randomUUID(), "Other question", "Other answer");
            return Flux.just(CustomerSupportDemo.text("14 days [1]"));
        }, 8192);

        var events = support.answerStream(ALICE, turnId, "Refund?").collectList().block(Duration.ofSeconds(5));

        assertThat(events).extracting(ServerSentEvent::event).contains("error").doesNotContain("complete");
        assertThat(history.find(ALICE, initial.generation(), turnId)).isEmpty();
        assertThat(history.recent(ALICE, 2).turns()).hasSize(1);
    }

    @Test
    void enforcesCombinedHistoryAndRetrievalBudgetBeforeCallingModel() {
        var calls = new AtomicInteger();
        var initial = history.create(ALICE);
        history.append(ALICE, initial, UUID.randomUUID(), "Earlier question", "long history ".repeat(2000));
        var observed = history.recent(ALICE, 1).version();
        var support = support(prompt -> {
            calls.incrementAndGet();
            return Flux.just(CustomerSupportDemo.text("14 days [1]"));
        }, 512);

        var events = support.answerStream(ALICE, UUID.randomUUID(), "Refund?")
            .collectList()
            .block(Duration.ofSeconds(5));

        assertThat(events).extracting(ServerSentEvent::event).contains("error").doesNotContain("complete");
        assertThat(calls).hasValue(0);
        assertThat(history.recent(ALICE, 1).version()).isEqualTo(observed);
    }

    @Test
    void directClientAnswerStreamExecutionAndOverrideCannotBypassBuiltInCitationPolicy() {
        var initial = history.create(ALICE);
        var invalid = support(prompt -> Flux.just(CustomerSupportDemo.text("Fabrication [99]")), 8192);
        var req = quick.start.boot.agentplatform.springai.AgentRequest.builder("Refund?")
            .tenantId(ALICE.tenant())
            .subjectId(ALICE.subject())
            .conversationId(ALICE.conversationId())
            .turnId(UUID.randomUUID())
            .build();

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> invalid.client().answer(req))
            .hasRootCauseMessage("answer has missing or invalid citations");
        StepVerifier.create(invalid.client().streamExecution(req).events())
            .expectNextMatches(quick.start.boot.agentplatform.springai.AgentStreamEvent.Start.class::isInstance)
            .expectNextMatches(quick.start.boot.agentplatform.springai.AgentStreamEvent.Delta.class::isInstance)
            .expectErrorSatisfies(err -> assertThat(err).hasRootCauseMessage("answer has missing or invalid citations"))
            .verify(Duration.ofSeconds(5));
        assertThat(history.recent(ALICE, 1).version()).isEqualTo(initial);

        // Even an Advisor setting answerOverride cannot bypass
        // CitationVerifier.groundedEvidencePolicy()
        var overrideAdvisor = new org.springframework.ai.chat.client.advisor.api.CallAdvisor() {
            @Override
            public String getName() {
                return "override";
            }

            @Override
            public int getOrder() {
                return 0;
            }

            @Override
            public org.springframework.ai.chat.client.ChatClientResponse adviseCall(
                    org.springframework.ai.chat.client.ChatClientRequest request,
                    org.springframework.ai.chat.client.advisor.api.CallAdvisorChain chain) {
                var ctx = quick.start.boot.agentplatform.springai.AgentRequestContext.from(request);
                var resp = chain.nextCall(request);
                ctx.setAnswerOverride(new quick.start.boot.agentplatform.springai.AgentClient.Answer("Override [999]",
                        quick.start.boot.agentplatform.springai.AnswerEvidenceStatus.RETRIEVAL_SOURCE_AVAILABLE, "",
                        ctx.evidence(), ctx.executionId()));
                return resp;
            }
        };
        var valid = support(prompt -> Flux.just(CustomerSupportDemo.text("14 days [1]")), 8192);
        var overrideReq = quick.start.boot.agentplatform.springai.AgentRequest.builder("Refund?")
            .tenantId(ALICE.tenant())
            .subjectId(ALICE.subject())
            .conversationId(ALICE.conversationId())
            .turnId(UUID.randomUUID())
            .configure(spec -> spec.advisors(overrideAdvisor))
            .build();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> valid.client().answer(overrideReq))
            .hasRootCauseMessage("answer has missing or invalid citations");
        assertThat(history.recent(ALICE, 1).version()).isEqualTo(initial);

        // Runtime + Scoped.request also enforces the same build-time citation policy and
        // auto-history
        var registry = new InMemoryAgentRegistry();
        registry.register(valid.client());
        var props = new AgentProperties(2000, 32000, "", Duration.ofSeconds(10), Duration.ofSeconds(5),
                Duration.ofSeconds(5));
        var runtime = new AgentRuntime(registry, props);
        var scoped = ConversationSupport.scoped(history, PersistentSupportConversation.NAMESPACE, 2);
        var runtimeReq = scoped.requestBuilder(ALICE, UUID.randomUUID(), "Refund?")
            .agentId(valid.client().id())
            .build();
        var runtimeAnswer = runtime.answer(runtimeReq);
        assertThat(PersistentSupportConversation.publicReply(runtimeAnswer).retrievedSources())
            .containsExactly(new CustomerSupportAgent.Source("refund-shop", "Shop refund policy"));
        assertThat(history.recent(ALICE, 2).turns()).hasSize(1);
    }

    private PersistentSupportConversation support(Function<Prompt, Flux<ChatResponse>> replies, int window) {
        ChatModel model = new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                return replies.apply(prompt).blockLast(Duration.ofSeconds(5));
            }

            @Override
            public Flux<ChatResponse> stream(Prompt prompt) {
                return replies.apply(prompt);
            }
        };
        var budget = ContextBudgetAdvisor.textTokens(window, 128, 0);
        return new PersistentSupportConversation(CustomerSupportDemo.factory(), model, history, SupportKnowledge.demo(),
                budget);
    }

}
