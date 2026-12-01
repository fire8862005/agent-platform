package quick.start.boot.agentplatform.conversation;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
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
import quick.start.boot.agentplatform.conversation.ConversationHistoryStore.Turn;
import quick.start.boot.agentplatform.springai.AgentClient.Answer;
import quick.start.boot.agentplatform.springai.AgentClientFactory;
import quick.start.boot.agentplatform.springai.AgentContentFormat;
import quick.start.boot.agentplatform.springai.AgentDefinition;
import quick.start.boot.agentplatform.springai.AgentRequestExecutor;
import quick.start.boot.agentplatform.springai.AgentStreamEvent;
import quick.start.boot.agentplatform.springai.AnswerEvidenceStatus;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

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

    @Test
    void projectsRecentTurnsWithoutDiscardingHistoryAndPagesAnObservedVersion() {
        var version = store.create(KEY);
        var first = UUID.randomUUID();
        assertThat(conversations.answer(KEY, first, "山东的省会是哪里？", request -> {
            assertThat(request.metadata().tenantId()).isEqualTo(KEY.tenant());
            assertThat(request.metadata().subjectId()).isEqualTo(KEY.subject());
            assertThat(request.metadata().conversationId()).isEqualTo(KEY.conversationId());
            return answer("济南");
        }).answer()).isEqualTo("济南");
        conversations.execute(KEY, UUID.randomUUID(), "那里有什么景点？", snapshot -> {
            assertThat(snapshot.turns()).extracting(Turn::answer).containsExactly("济南");
            return List.of("趵突泉");
        }, result -> Optional.of(result.getFirst()));
        var observed = store.recent(KEY, 1);
        assertThat(observed.turns()).extracting(Turn::answer).containsExactly("趵突泉");
        conversations.answer(KEY, UUID.randomUUID(), "再推荐一个", request -> answer("大明湖"));

        var reopened = new JdbcConversationHistoryStore(dataSource);
        assertThat(reopened.history(KEY, observed.version(), Optional.empty(), 1)).extracting(Turn::answer)
            .containsExactly("趵突泉");
        assertThat(reopened.history(KEY, observed.version(), Optional.of(2L), 1)).extracting(Turn::id)
            .containsExactly(first);
        assertThat(reopened.find(KEY, version.generation(), first))
            .contains(reopened.history(KEY, observed.version(), Optional.of(2L), 1).getFirst());
    }

    @Test
    void rejectsAConcurrentWriterAndRollsBackAnAppendWithADuplicateTurnId() {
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
        assertThatThrownBy(() -> store.append(KEY, observed.version(), first, "repeat", "repeat"))
            .isInstanceOf(Conflict.class);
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
    void skipsBlockedAndFailedAnswers() {
        var version = store.create(KEY);
        var blocked = new Answer("evidence required", AnswerEvidenceStatus.BLOCKED, null, List.of(), "run");
        assertThat(conversations.answer(KEY, UUID.randomUUID(), "q", request -> blocked)).isSameAs(blocked);
        assertThatThrownBy(() -> conversations.answer(KEY, UUID.randomUUID(), "q", request -> {
            throw new IllegalStateException("model failed");
        })).hasMessage("model failed");
        assertThat(store.recent(KEY, 1).version()).isEqualTo(version);
    }

    @Test
    void passesOnlyRecentCompleteTurnsToTheModelViaAgentClient() {
        var initial = store.create(KEY);
        store.append(KEY, initial, UUID.randomUUID(), "old question", "old answer");
        store.append(KEY, store.recent(KEY, 1).version(), UUID.randomUUID(), "recent question", "recent answer");

        var model = mock(ChatModel.class);
        when(model.getOptions()).thenReturn(ToolCallingChatOptions.builder().build());
        when(model.call(any(Prompt.class))).thenAnswer(invocation -> {
            Prompt prompt = invocation.getArgument(0);
            assertThat(prompt.getInstructions()).extracting(Message::getText)
                .containsExactly("recent question", "recent answer", "follow-up");
            return new ChatResponse(List.of(new Generation(new AssistantMessage("follow-up answer"))));
        });
        var properties = new AgentProperties(2000, 32000, "", Duration.ofMinutes(3), Duration.ofSeconds(5),
                Duration.ofSeconds(5));
        var executor = new AgentRequestExecutor(ignored -> List.of(), new ObjectMapper(), properties,
                ObservationRegistry.NOOP);
        var client = new AgentClientFactory(executor, properties)
            .create(AgentDefinition.builder("support", ChatClient.builder(model).build()).build());

        assertThat(conversations.answer(KEY, UUID.randomUUID(), "follow-up", client::answer).answer())
            .isEqualTo("follow-up answer");
        assertThat(store.recent(KEY, 3).turns()).extracting(Turn::answer)
            .containsExactly("old answer", "recent answer", "follow-up answer");
    }

    @Test
    void sendsStreamCompletionAfterCommitAndSkipsAnIncompleteOrFailedStream() {
        var version = store.create(KEY);
        UUID id = UUID.randomUUID();
        var start = new AgentStreamEvent.Start("run");
        var delta = new AgentStreamEvent.Delta("run", "a", AgentContentFormat.PLAIN_TEXT);
        var complete = new AgentStreamEvent.Complete(answer("a"));
        StepVerifier
            .create(conversations.answerStream(KEY, UUID.randomUUID(), "q",
                    request -> Flux.concat(Flux.just(start, delta, complete),
                            Flux.error(new IllegalStateException("late")))))
            .expectNext(start, delta)
            .expectErrorMessage("late")
            .verify(Duration.ofSeconds(5));
        StepVerifier.create(conversations.answerStream(KEY, UUID.randomUUID(), "q", request -> Flux.just(start, delta)))
            .expectNext(start, delta)
            .expectErrorMessage("conversation stream ended without a Complete event")
            .verify(Duration.ofSeconds(5));
        StepVerifier
            .create(conversations.answerStream(KEY, UUID.randomUUID(), "q",
                    request -> Flux.concat(Flux.just(start, delta), Flux.never())))
            .expectNext(start, delta)
            .thenCancel()
            .verify(Duration.ofSeconds(5));
        assertThat(store.recent(KEY, 1).turns()).isEmpty();

        StepVerifier.create(conversations.answerStream(KEY, id, "q", builder -> {
            assertThat(builder.agentId("support").build().metadata().agentId()).isEqualTo("support");
            return Flux.just(start, delta, complete);
        }, result -> Optional.of("projected answer"))).expectNext(start, delta).assertNext(event -> {
            assertThat(event).isEqualTo(complete);
            assertThat(store.find(KEY, version.generation(), id)).get()
                .extracting(Turn::answer)
                .isEqualTo("projected answer");
        }).expectComplete().verify(Duration.ofSeconds(5));
    }

    @Test
    void doesNotDeliverSuccessfulStreamCompletionAfterACommitConflict() {
        var version = store.create(KEY);
        UUID turnId = UUID.randomUUID();
        var complete = new AgentStreamEvent.Complete(answer("a"));
        StepVerifier.create(conversations.answerStream(KEY, turnId, "q", request -> Flux.defer(() -> {
            store.append(KEY, version, UUID.randomUUID(), "other question", "other answer");
            return Flux.just(new AgentStreamEvent.Start("run"), complete);
        }))).expectNext(new AgentStreamEvent.Start("run")).expectError(Conflict.class).verify(Duration.ofSeconds(5));
        assertThat(store.find(KEY, version.generation(), turnId)).isEmpty();
    }

    private static Answer answer(String text) {
        return new Answer(text, AnswerEvidenceStatus.NO_SOURCE, null, List.of(), "run");
    }

}
