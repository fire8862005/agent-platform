package quick.start.boot.agentplatform.conversation;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Duration;
import javax.sql.DataSource;
import org.springframework.dao.QueryTimeoutException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import io.micrometer.observation.ObservationRegistry;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import quick.start.boot.agentplatform.conversation.ConversationHistoryStore.Conflict;
import quick.start.boot.agentplatform.conversation.ConversationHistoryStore.Key;
import quick.start.boot.agentplatform.conversation.ConversationHistoryStore.NotFound;
import quick.start.boot.agentplatform.conversation.ConversationHistoryStore.Snapshot;
import quick.start.boot.agentplatform.conversation.ConversationHistoryStore.Turn;
import quick.start.boot.agentplatform.conversation.ConversationHistoryStore.Version;
import quick.start.boot.agentplatform.core.ExecutionEventSink;
import quick.start.boot.agentplatform.springai.AgentClient;
import quick.start.boot.agentplatform.springai.AgentClientFactory;
import quick.start.boot.agentplatform.springai.AgentExecutionException;
import quick.start.boot.agentplatform.springai.AgentExecutionLimits;
import quick.start.boot.agentplatform.springai.AgentExecutionMetrics;
import quick.start.boot.agentplatform.springai.AgentRequest;
import quick.start.boot.agentplatform.springai.AgentRequestExecutor;
import quick.start.boot.agentplatform.springai.AgentStreamEvent;
import quick.start.boot.agentplatform.springai.AnswerEvidenceStatus;
import quick.start.boot.agentplatform.springai.EvidencePolicy;
import quick.start.boot.agentplatform.springai.StrictEvidencePolicy;
import quick.start.boot.agentplatform.springai.ToolResultPolicy;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ConversationSupportTest {

    private static final Key KEY = new Key("support", "tenant", "subject", "chat");

    private JdbcDataSource dataSource;

    private JdbcConversationHistoryStore store;

    private ConversationSupport conversations;

    @BeforeEach
    void setUp() {
        dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        new ResourceDatabasePopulator(new ClassPathResource("agent-conversation-schema.sql")).execute(dataSource);
        store = new JdbcConversationHistoryStore(dataSource);
        conversations = new ConversationSupport(store, 1);
    }

    private static AgentClientFactory factory() {
        return factory(Duration.ofMinutes(3), AgentExecutionMetrics.NOOP);
    }

    private static AgentClientFactory factory(Duration executionTimeout, AgentExecutionMetrics metrics) {
        var properties = new AgentProperties(2000, 32000, "", executionTimeout, Duration.ofSeconds(5),
                Duration.ofSeconds(5));
        var executor = new AgentRequestExecutor(ignored -> List.of(), new ObjectMapper(), properties,
                ObservationRegistry.NOOP, ExecutionEventSink.NOOP, AgentExecutionLimits.DEFAULT,
                ToolResultPolicy.DEFAULT, metrics);
        return new AgentClientFactory(executor, properties);
    }

    private static AgentRequest request(Key key, UUID turnId, String question) {
        return AgentRequest.builder(question)
            .tenantId(key.tenant())
            .subjectId(key.subject())
            .conversationId(key.conversationId())
            .turnId(turnId)
            .build();
    }

    private static ChatModel staticModel(String reply) {
        return new ChatModel() {
            @Override
            public ToolCallingChatOptions getOptions() {
                return ToolCallingChatOptions.builder().build();
            }

            @Override
            public ChatResponse call(Prompt prompt) {
                return new ChatResponse(List.of(new Generation(new AssistantMessage(reply))));
            }

            @Override
            public Flux<ChatResponse> stream(Prompt prompt) {
                return Flux.just(call(prompt));
            }
        };
    }

    @Test
    void projectsRecentTurnsWithoutDiscardingHistoryAndPagesAnObservedVersion() {
        var version = store.create(KEY);
        var first = UUID.randomUUID();
        var client = factory().builder("support", ChatClient.builder(staticModel("济南")))
            .apply(ConversationSupport.history(store, KEY.namespace(), 1))
            .build();
        assertThat(client.answer(request(KEY, first, "山东的省会是哪里？")).answer()).isEqualTo("济南");

        // 高级顶层 execute 保留非 Answer 任意结果投影
        conversations.execute(KEY, UUID.randomUUID(), "那里有什么景点？", snapshot -> {
            assertThat(snapshot.turns()).extracting(Turn::answer).containsExactly("济南");
            return List.of("趵突泉");
        }, result -> Optional.of(result.getFirst()));
        var observed = store.recent(KEY, 1);
        assertThat(observed.turns()).extracting(Turn::answer).containsExactly("趵突泉");

        var thirdClient = factory().builder("support", ChatClient.builder(staticModel("大明湖")))
            .apply(ConversationSupport.history(store, KEY.namespace(), 1))
            .build();
        thirdClient.answer(request(KEY, UUID.randomUUID(), "再推荐一个"));

        var reopened = new JdbcConversationHistoryStore(dataSource);
        assertThat(reopened.history(KEY, observed.version(), Optional.empty(), 1)).extracting(Turn::answer)
            .containsExactly("趵突泉");
        assertThat(reopened.history(KEY, observed.version(), Optional.of(2L), 1)).extracting(Turn::id)
            .containsExactly(first);
        assertThat(reopened.find(KEY, version.generation(), first))
            .contains(reopened.history(KEY, observed.version(), Optional.of(2L), 1).getFirst());
    }

    @Test
    void rejectsAConcurrentWriterAndRejectsDuplicateTurnIdEvenWithIdenticalContent() {
        var initial = store.create(KEY);
        var otherStore = new JdbcConversationHistoryStore(dataSource);
        var first = UUID.randomUUID();
        try (var worker = Executors.newSingleThreadExecutor()) {
            assertThatThrownBy(() -> conversations.execute(KEY, UUID.randomUUID(), "earlier request", snapshot -> {
                CompletableFuture
                    .supplyAsync(() -> otherStore.append(KEY, snapshot.version(), first, "question", "answer"), worker)
                    .orTimeout(5, TimeUnit.SECONDS)
                    .join();
                return "stale answer";
            }, Optional::of)).isInstanceOf(Conflict.class);
        }
        var observed = store.recent(KEY, 3);
        assertThat(observed.version().revision()).isEqualTo(initial.revision() + 1);

        // 无论内容相同或不同，同一 generation 重复 turnId 一律 Conflict
        var client = factory().builder("dup", ChatClient.builder(staticModel("answer")))
            .apply(ConversationSupport.history(store, KEY.namespace(), 2))
            .build();
        assertThatThrownBy(() -> client.answer(request(KEY, first, "question")))
            .isInstanceOf(AgentExecutionException.class)
            .hasCauseInstanceOf(Conflict.class);
        assertThat(store.recent(KEY, 3)).isEqualTo(observed);
    }

    @Test
    void isolatesScopesAndPreventsAStaleRequestFromWritingAfterRecreation() {
        var original = store.create(KEY);
        UUID oldTurn = UUID.randomUUID();
        store.append(KEY, original, oldTurn, "q", "a");
        for (var other : List.of(new Key("other", KEY.tenant(), KEY.subject(), KEY.conversationId()),
                new Key(KEY.namespace(), "other", KEY.subject(), KEY.conversationId()),
                new Key(KEY.namespace(), KEY.tenant(), "other", KEY.conversationId()))) {
            assertThatThrownBy(() -> store.recent(other, 1)).isInstanceOf(NotFound.class);
            assertThat(store.find(other, original.generation(), oldTurn)).isEmpty();
        }
        assertThat(store.delete(KEY, original.generation())).isTrue();
        var recreated = store.create(KEY);
        assertThat(store.find(KEY, original.generation(), oldTurn)).isEmpty();
        assertThat(store.delete(KEY, original.generation())).isFalse();
        assertThatThrownBy(() -> store.append(KEY, original, UUID.randomUUID(), "stale", "stale"))
            .isInstanceOf(Conflict.class);
        assertThat(store.recent(KEY, 1).version()).isEqualTo(recreated);
    }

    @Test
    void skipsBlockedAndFailedAnswersAndCannotBypassBlockedWithCustomProjection() {
        var version = store.create(KEY);
        var blockedClient = factory().builder("strict", ChatClient.builder(staticModel("unverified")))
            .evidencePolicy(new StrictEvidencePolicy())
            .apply(ConversationSupport.history(store, KEY.namespace(), 1, answer -> Optional.of("forced")))
            .build();
        var blocked = blockedClient.answer(request(KEY, UUID.randomUUID(), "q"));
        assertThat(blocked.evidenceStatus()).isEqualTo(AnswerEvidenceStatus.BLOCKED);

        var failingClient = factory().builder("fail", ChatClient.builder(prompt -> {
            throw new IllegalStateException("model failed");
        })).apply(ConversationSupport.history(store, KEY.namespace(), 1)).build();
        assertThatThrownBy(() -> failingClient.answer(request(KEY, UUID.randomUUID(), "q")))
            .isInstanceOf(AgentExecutionException.class)
            .hasRootCauseMessage("model failed");

        assertThat(store.recent(KEY, 1).version()).isEqualTo(version);
    }

    @Test
    void passesOnlyRecentCompleteTurnsToTheModelViaAgentClient() {
        var initial = store.create(KEY);
        store.append(KEY, initial, UUID.randomUUID(), "old question", "old answer");
        store.append(KEY, store.recent(KEY, 1).version(), UUID.randomUUID(), "recent question", "recent answer");

        ChatModel model = prompt -> {
            assertThat(prompt.getInstructions()).extracting(Message::getText)
                .containsExactly("recent question", "recent answer", "follow-up");
            return new ChatResponse(List.of(new Generation(new AssistantMessage("follow-up answer"))));
        };
        var client = factory().builder("support", ChatClient.builder(model))
            .apply(ConversationSupport.history(store, KEY.namespace(), 1))
            .build();

        assertThat(client.answer(request(KEY, UUID.randomUUID(), "follow-up")).answer()).isEqualTo("follow-up answer");
        assertThat(store.recent(KEY, 3).turns()).extracting(Turn::answer)
            .containsExactly("old answer", "recent answer", "follow-up answer");
    }

    @Test
    void sendsStreamCompletionAfterCommitSkipsIncompleteAndRejectsResubscriptionWithSameTurnId() {
        var version = store.create(KEY);
        UUID id = UUID.randomUUID();
        var failingModel = new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                throw new UnsupportedOperationException();
            }

            @Override
            public Flux<ChatResponse> stream(Prompt prompt) {
                return Flux.concat(Flux.just(new ChatResponse(List.of(new Generation(new AssistantMessage("a"))))),
                        Flux.error(new IllegalStateException("late")));
            }
        };
        var failingClient = factory().builder("stream-fail", ChatClient.builder(failingModel))
            .apply(ConversationSupport.history(store, KEY.namespace(), 1))
            .build();
        StepVerifier.create(failingClient.answerStream(request(KEY, UUID.randomUUID(), "q")))
            .expectNextMatches(AgentStreamEvent.Start.class::isInstance)
            .expectNextMatches(AgentStreamEvent.Delta.class::isInstance)
            .expectErrorSatisfies(err -> assertThat(err).hasRootCauseMessage("late"))
            .verify(Duration.ofSeconds(5));

        var stalledModel = new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                throw new UnsupportedOperationException();
            }

            @Override
            public Flux<ChatResponse> stream(Prompt prompt) {
                return Flux.concat(Flux.just(new ChatResponse(List.of(new Generation(new AssistantMessage("a"))))),
                        Flux.never());
            }
        };
        var stalledClient = factory().builder("stream-cancel", ChatClient.builder(stalledModel))
            .apply(ConversationSupport.history(store, KEY.namespace(), 1))
            .build();
        StepVerifier.create(stalledClient.answerStream(request(KEY, UUID.randomUUID(), "q")))
            .expectNextMatches(AgentStreamEvent.Start.class::isInstance)
            .expectNextMatches(AgentStreamEvent.Delta.class::isInstance)
            .thenCancel()
            .verify(Duration.ofSeconds(5));
        assertThat(store.recent(KEY, 1).turns()).isEmpty();

        var projectedClient = factory().builder("stream-ok", ChatClient.builder(staticModel("a")))
            .apply(ConversationSupport.history(store, KEY.namespace(), 1, result -> Optional.of("projected answer")))
            .build();
        var stream = projectedClient.answerStream(request(KEY, id, "q"));
        StepVerifier.create(stream)
            .expectNextMatches(AgentStreamEvent.Start.class::isInstance)
            .expectNextMatches(AgentStreamEvent.Delta.class::isInstance)
            .assertNext(event -> {
                assertThat(event).isInstanceOf(AgentStreamEvent.Complete.class);
                assertThat(store.find(KEY, version.generation(), id)).get()
                    .extracting(Turn::answer)
                    .isEqualTo("projected answer");
            })
            .expectComplete()
            .verify(Duration.ofSeconds(5));

        // 同一带 turnId 的流重复订阅：第二次提交一律 Conflict
        StepVerifier.create(stream)
            .expectNextMatches(AgentStreamEvent.Start.class::isInstance)
            .expectNextMatches(AgentStreamEvent.Delta.class::isInstance)
            .expectErrorSatisfies(err -> assertThat(err).hasCauseInstanceOf(Conflict.class))
            .verify(Duration.ofSeconds(5));
    }

    @Test
    void doesNotDeliverSuccessfulStreamCompletionAfterACommitConflictAndValidatesFieldsSynchronously() {
        var version = store.create(KEY);
        UUID turnId = UUID.randomUUID();
        var model = new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                throw new UnsupportedOperationException();
            }

            @Override
            public Flux<ChatResponse> stream(Prompt prompt) {
                return Flux.defer(() -> {
                    store.append(KEY, version, UUID.randomUUID(), "other question", "other answer");
                    return Flux.just(new ChatResponse(List.of(new Generation(new AssistantMessage("a")))));
                });
            }
        };
        var client = factory().builder("conflict", ChatClient.builder(model))
            .apply(ConversationSupport.history(store, KEY.namespace(), 1))
            .build();

        assertThatIllegalArgumentException().isThrownBy(() -> client.answerStream(AgentRequest.of("q")));

        StepVerifier.create(client.answerStream(request(KEY, turnId, "q")))
            .expectNextMatches(AgentStreamEvent.Start.class::isInstance)
            .expectNextMatches(AgentStreamEvent.Delta.class::isInstance)
            .expectErrorSatisfies(err -> assertThat(err).hasCauseInstanceOf(Conflict.class))
            .verify(Duration.ofSeconds(5));
        assertThat(store.find(KEY, version.generation(), turnId)).isEmpty();
    }

    @Test
    void topLevelExecuteSkipsWriteOnEmptyProjection() {
        var version = store.create(KEY);
        var result = conversations.execute(KEY, UUID.randomUUID(), "q", snapshot -> "ignored", r -> Optional.empty());
        assertThat(result).isEqualTo("ignored");
        assertThat(store.recent(KEY, 1).version()).isEqualTo(version);
    }

    @Test
    void sharedClientIsolatesConcurrentSubjectsAndConversationsWithoutCrossTalk() throws Exception {
        var alice = new Key("support", "tenant-a", "alice", "chat-1");
        var bob = new Key("support", "tenant-a", "bob", "chat-1");
        var carol = new Key("support", "tenant-b", "alice", "chat-1");
        var keys = List.of(alice, bob, carol);
        keys.forEach(key -> {
            var v = store.create(key);
            store.append(key, v, UUID.randomUUID(), "prior-q-" + key.tenant() + "-" + key.subject(),
                    "prior-a-" + key.tenant() + "-" + key.subject());
        });
        ChatModel echoModel = new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                var texts = prompt.getInstructions().stream().map(Message::getText).toList();
                return new ChatResponse(List.of(new Generation(new AssistantMessage(String.join("|", texts)))));
            }

            @Override
            public Flux<ChatResponse> stream(Prompt prompt) {
                return Flux.just(call(prompt)).delayElements(Duration.ofMillis(10));
            }
        };
        var shared = factory().builder("shared-support", ChatClient.builder(echoModel))
            .apply(ConversationSupport.history(store, "support", 2))
            .build();

        try (var pool = Executors.newFixedThreadPool(3)) {
            var futures = keys.stream().map(key -> CompletableFuture.supplyAsync(() -> {
                var req = request(key, UUID.randomUUID(), "ask-" + key.tenant() + "-" + key.subject());
                return shared.answerStream(req)
                    .ofType(AgentStreamEvent.Complete.class)
                    .blockLast(Duration.ofSeconds(5))
                    .result();
            }, pool)).toList();
            var answers = futures.stream().map(CompletableFuture::join).toList();
            for (int i = 0; i < keys.size(); i++) {
                var key = keys.get(i);
                var tag = key.tenant() + "-" + key.subject();
                assertThat(answers.get(i).answer()).isEqualTo("prior-q-" + tag + "|prior-a-" + tag + "|ask-" + tag);
                assertThat(store.recent(key, 5).turns()).extracting(Turn::question)
                    .containsExactly("prior-q-" + tag, "ask-" + tag);
            }
        }
    }

    @Test
    void cancellationDuringBlockedProjectionDoesNotInvokeStoreAppend() throws Exception {
        var version = store.create(KEY);
        var appendCalls = new AtomicInteger();
        var countingStore = countingAppendStore(store, appendCalls);
        var enteredProjection = new CountDownLatch(1);
        var releaseProjection = new CountDownLatch(1);
        var projectionExited = new CountDownLatch(1);
        var completed = new AtomicBoolean();
        var outcomes = new CopyOnWriteArrayList<AgentExecutionMetrics.Outcome>();

        var client = factory(Duration.ofSeconds(5), m -> outcomes.add(m.outcome()))
            .builder("cancel-projection", ChatClient.builder(staticModel("projected-answer")))
            .apply(ConversationSupport.history(countingStore, KEY.namespace(), 1, answer -> {
                enteredProjection.countDown();
                try {
                    awaitUninterruptibly(releaseProjection);
                    return Optional.of(answer.answer());
                }
                finally {
                    projectionExited.countDown();
                }
            }))
            .build();

        UUID turnId = UUID.randomUUID();
        var subscription = client.answerStream(request(KEY, turnId, "q")).subscribe(event -> {
            if (event instanceof AgentStreamEvent.Complete) {
                completed.set(true);
            }
        });
        assertThat(enteredProjection.await(2, TimeUnit.SECONDS)).isTrue();
        long cancelStart = System.nanoTime();
        subscription.dispose();
        long cancelMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - cancelStart);
        assertThat(cancelMs).isLessThan(500);

        releaseProjection.countDown();
        assertThat(projectionExited.await(2, TimeUnit.SECONDS)).isTrue();
        Thread.sleep(100);

        assertThat(appendCalls).hasValue(0);
        assertThat(completed).isFalse();
        assertThat(store.find(KEY, version.generation(), turnId)).isEmpty();
        assertThat(outcomes).containsExactly(AgentExecutionMetrics.Outcome.CANCELLED);
    }

    @Test
    void timeoutDuringBlockedProjectionDoesNotInvokeStoreAppend() throws Exception {
        var version = store.create(KEY);
        var appendCalls = new AtomicInteger();
        var countingStore = countingAppendStore(store, appendCalls);
        var enteredProjection = new CountDownLatch(1);
        var releaseProjection = new CountDownLatch(1);
        var projectionExited = new CountDownLatch(1);
        var completed = new AtomicBoolean();
        var errorFuture = new CompletableFuture<Throwable>();
        var outcomes = new CopyOnWriteArrayList<AgentExecutionMetrics.Outcome>();

        var client = factory(Duration.ofMillis(180), m -> outcomes.add(m.outcome()))
            .builder("timeout-projection", ChatClient.builder(staticModel("projected-answer")))
            .apply(ConversationSupport.history(countingStore, KEY.namespace(), 1, answer -> {
                enteredProjection.countDown();
                try {
                    awaitUninterruptibly(releaseProjection);
                    return Optional.of(answer.answer());
                }
                finally {
                    projectionExited.countDown();
                }
            }))
            .build();

        UUID turnId = UUID.randomUUID();
        client.answerStream(request(KEY, turnId, "q")).subscribe(event -> {
            if (event instanceof AgentStreamEvent.Complete) {
                completed.set(true);
            }
        }, errorFuture::complete);

        assertThat(enteredProjection.await(2, TimeUnit.SECONDS)).isTrue();
        Throwable error = errorFuture.get(1, TimeUnit.SECONDS);
        assertThat(error).isInstanceOf(AgentExecutionException.class).hasCauseInstanceOf(TimeoutException.class);
        assertThat(completed).isFalse();

        releaseProjection.countDown();
        assertThat(projectionExited.await(2, TimeUnit.SECONDS)).isTrue();
        Thread.sleep(100);

        assertThat(appendCalls).hasValue(0);
        assertThat(completed).isFalse();
        assertThat(store.find(KEY, version.generation(), turnId)).isEmpty();
        assertThat(outcomes).containsExactly(AgentExecutionMetrics.Outcome.TIMED_OUT);
    }

    @Test
    void jdbcStoreAppliesRemainingDeadlineAsStatementQueryTimeout() {
        var recordedTimeouts = new CopyOnWriteArrayList<Integer>();
        DataSource recordingDataSource = (DataSource) Proxy.newProxyInstance(DataSource.class.getClassLoader(),
                new Class<?>[] { DataSource.class }, (proxy, method, args) -> {
                    Object result = method.invoke(dataSource, args);
                    if (result instanceof Connection connection) {
                        return Proxy.newProxyInstance(Connection.class.getClassLoader(),
                                new Class<?>[] { Connection.class }, (connProxy, connMethod, connArgs) -> {
                                    Object stmt = connMethod.invoke(connection, connArgs);
                                    if (stmt instanceof PreparedStatement ps) {
                                        return Proxy.newProxyInstance(PreparedStatement.class.getClassLoader(),
                                                new Class<?>[] { PreparedStatement.class },
                                                (psProxy, psMethod, psArgs) -> {
                                                    if ("setQueryTimeout".equals(psMethod.getName()) && psArgs != null
                                                            && psArgs.length == 1) {
                                                        recordedTimeouts.add((Integer) psArgs[0]);
                                                    }
                                                    return psMethod.invoke(ps, psArgs);
                                                });
                                    }
                                    return stmt;
                                });
                    }
                    return result;
                });

        var boundedStore = new JdbcConversationHistoryStore(recordingDataSource);
        boundedStore.create(KEY);
        var client = factory(Duration.ofSeconds(3), AgentExecutionMetrics.NOOP)
            .builder("jdbc-timeout", ChatClient.builder(staticModel("bounded-answer")))
            .apply(ConversationSupport.history(boundedStore, KEY.namespace(), 1))
            .build();
        assertThat(client.answer(request(KEY, UUID.randomUUID(), "q")).answer()).isEqualTo("bounded-answer");
        assertThat(recordedTimeouts).isNotEmpty().allSatisfy(seconds -> assertThat(seconds).isBetween(1, 3));

        var snapshot = boundedStore.recent(KEY, 1, Duration.ofMillis(250));
        assertThat(snapshot.turns()).hasSize(1);
        assertThatThrownBy(() -> boundedStore.recent(KEY, 1, Duration.ZERO)).isInstanceOf(QueryTimeoutException.class);
        assertThatThrownBy(
                () -> boundedStore.append(KEY, snapshot.version(), UUID.randomUUID(), "q", "a", Duration.ZERO))
            .isInstanceOf(QueryTimeoutException.class);
    }

    private static ConversationHistoryStore countingAppendStore(ConversationHistoryStore delegate,
            AtomicInteger appendCalls) {
        return new ConversationHistoryStore() {
            @Override
            public Version create(Key key) {
                return delegate.create(key);
            }

            @Override
            public Snapshot recent(Key key, int limit) {
                return delegate.recent(key, limit);
            }

            @Override
            public List<Turn> history(Key key, Version observed, Optional<Long> before, int limit) {
                return delegate.history(key, observed, before, limit);
            }

            @Override
            public Optional<Turn> find(Key key, UUID generation, UUID turnId) {
                return delegate.find(key, generation, turnId);
            }

            @Override
            public Turn append(Key key, Version expected, UUID turnId, String question, String answer) {
                appendCalls.incrementAndGet();
                return delegate.append(key, expected, turnId, question, answer);
            }

            @Override
            public boolean delete(Key key, UUID generation) {
                return delegate.delete(key, generation);
            }
        };
    }

    private static void awaitUninterruptibly(CountDownLatch latch) {
        boolean interrupted = false;
        try {
            while (true) {
                try {
                    latch.await();
                    return;
                }
                catch (InterruptedException ignored) {
                    interrupted = true;
                }
            }
        }
        finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

}
