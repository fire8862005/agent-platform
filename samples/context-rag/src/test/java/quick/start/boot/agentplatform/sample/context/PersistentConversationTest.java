package quick.start.boot.agentplatform.sample.context;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.memory.repository.jdbc.JdbcChatMemoryRepository;
import org.springframework.ai.chat.memory.ChatMemoryRepository;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class PersistentConversationTest {

    @TempDir
    Path directory;

    private final ConversationKey key = new ConversationKey("tenant-a", "alice", "same-id");

    @Test
    void reloadsSuccessfulTurnsAndDoesNotSaveFailedTurnsOrOtherOwners() {
        String url = "jdbc:h2:file:" + directory.resolve("memory").toAbsolutePath();
        var failed = new AtomicBoolean();
        ChatModel model = prompt -> {
            if (failed.get())
                throw new IllegalStateException("model failed");
            return response("messages=" + prompt.getInstructions().size());
        };
        var service = open(url, model);
        assertThat(service.answer(key, "first")).isEqualTo("messages=1");
        failed.set(true);
        assertThatThrownBy(() -> service.answer(key, "failed question")).hasMessageContaining("model failed");
        var restarted = open(url, prompt -> response("messages=" + prompt.getInstructions().size()));
        assertThat(restarted.answer(key, "second")).isEqualTo("messages=3");
        assertThat(restarted.history(key)).hasSize(4)
            .allSatisfy(message -> assertThat(message.getText()).doesNotContain("failed"));
        assertThat(restarted.history(new ConversationKey("tenant-b", "alice", "same-id"))).isEmpty();
        assertThat(restarted.history(new ConversationKey("tenant-a", "bob", "same-id"))).isEmpty();
    }

    @Test
    void concurrentWritersAcrossServiceInstancesConflictWithoutOverwriting() throws Exception {
        String url = "jdbc:h2:file:" + directory.resolve("concurrent").toAbsolutePath();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var slow = open(url, prompt -> {
            entered.countDown();
            try {
                if (!release.await(5, TimeUnit.SECONDS))
                    throw new IllegalStateException("test timeout");
            }
            catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(error);
            }
            return response("losing answer");
        });
        var fast = open(url, prompt -> response("winning answer"));
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var result = workers.submit(() -> slow.answer(key, "slow"));
            try {
                assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
                assertThat(fast.answer(key, "fast")).isEqualTo("winning answer");
            }
            finally {
                release.countDown();
            }
            assertThatThrownBy(() -> result.get(5, TimeUnit.SECONDS))
                .hasCauseInstanceOf(java.util.ConcurrentModificationException.class);
        }
        assertThat(fast.history(key)).extracting(message -> message.getText())
            .containsExactly("fast", "winning answer");
    }

    @Test
    void identityEncodingHasNoDelimiterCollisions() {
        assertThat(new ConversationKey("a.b", "c", "d").storageId())
            .isNotEqualTo(new ConversationKey("a", "b.c", "d").storageId());
        assertThatThrownBy(() -> new ConversationKey("", "alice", "c")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rollsBackHistoryAndRevisionIfPersistenceFailsAfterWriting() {
        String url = "jdbc:h2:file:" + directory.resolve("rollback").toAbsolutePath();
        var normal = open(url, prompt -> response("saved"));
        normal.answer(key, "seed");
        var failing = open(url, prompt -> response("must roll back"), repository -> {
            var spy = spy(repository);
            doAnswer(invocation -> {
                repository.saveAll(invocation.getArgument(0), invocation.getArgument(1));
                throw new IllegalStateException("storage failed");
            }).when(spy).saveAll(anyString(), anyList());
            return spy;
        });
        assertThatThrownBy(() -> failing.answer(key, "failed turn")).hasMessageContaining("storage failed");
        assertThat(normal.history(key)).extracting(message -> message.getText()).containsExactly("seed", "saved");
        assertThat(normal.answer(key, "retry explicitly")).isEqualTo("saved");
        assertThat(normal.history(key)).hasSize(4);
    }

    @Test
    void retainsCompletePairsAndRejectsTruncatedOrEmptyResponses() {
        String url = "jdbc:h2:file:" + directory.resolve("retention").toAbsolutePath();
        var normal = open(url, prompt -> response("saved"));
        for (int index = 0; index < 12; index++)
            normal.answer(key, "question-" + index);
        assertThat(normal.history(key)).hasSize(20);
        assertThat(normal.history(key).getFirst().getText()).isEqualTo("question-2");
        assertThatThrownBy(() -> normal.answer(key, " ")).hasMessageContaining("question is blank");
        var truncated = open(url, prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage("partial"),
                ChatGenerationMetadata.builder().finishReason("length").build()))));
        assertThatThrownBy(() -> truncated.answer(key, "incomplete")).hasMessageContaining("incomplete");
        var empty = open(url, prompt -> response(""));
        assertThatThrownBy(() -> empty.answer(key, "empty")).hasMessageContaining("empty conversation");
        assertThat(normal.history(key)).hasSize(20);
    }

    private PersistentConversation open(String url, ChatModel model) {
        return open(url, model, java.util.function.Function.identity());
    }

    private PersistentConversation open(String url, ChatModel model,
            java.util.function.Function<ChatMemoryRepository, ChatMemoryRepository> decorate) {
        var dataSource = new DriverManagerDataSource(url, "sa", "");
        new ResourceDatabasePopulator(new ClassPathResource("sample-schema.sql")).execute(dataSource);
        var jdbc = new JdbcTemplate(dataSource);
        var transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        var repository = JdbcChatMemoryRepository.builder().dataSource(dataSource).build();
        return new PersistentConversation(ChatClient.builder(model).build(), decorate.apply(repository),
                new PersistentConversation.Storage(jdbc, transactions));
    }

    private static ChatResponse response(String text) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
    }

}
