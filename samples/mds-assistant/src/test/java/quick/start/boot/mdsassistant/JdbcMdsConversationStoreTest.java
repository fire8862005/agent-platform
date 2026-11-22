package quick.start.boot.mdsassistant;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.stream.IntStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JdbcMdsConversationStoreTest {

    @TempDir
    Path directory;

    private final JdbcMdsConversationStore.Owner alice = new JdbcMdsConversationStore.Owner("issuer", "alice");

    private final String conversationId = "00000000-0000-4000-8000-000000000001";

    @Test
    void persistsAcrossRestartAndSeparatesIssuerSubjectAndConversation() {
        var first = open("persisted");
        var snapshot = first.open(alice, conversationId);
        first.append(alice, conversationId, snapshot.generation(), snapshot.revision(), "question", "answer");

        var restarted = open("persisted");

        var turns = restarted.open(alice, conversationId).turns();
        assertThat(turns).extracting(JdbcMdsConversationStore.Turn::question).containsExactly("question");
        assertThat(turns).extracting(JdbcMdsConversationStore.Turn::answer).containsExactly("answer");
        assertThat(turns.getFirst().occurredAt()).isNotNull();
        assertThat(restarted.history(new JdbcMdsConversationStore.Owner("issuer", "bob"), conversationId)).isEmpty();
        assertThat(restarted.history(new JdbcMdsConversationStore.Owner("other-issuer", "alice"), conversationId))
            .isEmpty();
        assertThat(restarted.history(alice, "00000000-0000-4000-8000-000000000002")).isEmpty();
    }

    @Test
    void plannerSnapshotLoadsOnlyTheLatestTenTurnsInConversationOrder() {
        var store = open("window");
        var initial = store.open(alice, conversationId);
        var questions = IntStream.rangeClosed(1, 12).mapToObj(number -> "question " + number).toList();
        long revision = initial.revision();
        for (String question : questions) {
            revision = store.append(alice, conversationId, initial.generation(), revision, question, "answer");
        }

        var snapshot = store.open(alice, conversationId);
        assertThat(snapshot.revision()).isEqualTo(12);
        assertThat(snapshot.turns()).extracting(JdbcMdsConversationStore.Turn::question)
            .containsExactlyElementsOf(questions.subList(2, 12));
        assertThat(store.history(alice, conversationId)).extracting(JdbcMdsConversationStore.Turn::question)
            .containsExactlyElementsOf(questions);
    }

    @Test
    void concurrentWritersConflictWithoutLosingTheWinningTurn() throws Exception {
        var slow = open("concurrent");
        var fast = open("concurrent");
        var snapshot = slow.open(alice, conversationId);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var result = workers.submit(() -> {
                entered.countDown();
                release.await();
                slow.append(alice, conversationId, snapshot.generation(), snapshot.revision(), "slow", "loser");
                return null;
            });
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            fast.append(alice, conversationId, snapshot.generation(), snapshot.revision(), "fast", "winner");
            release.countDown();
            assertThatThrownBy(() -> result.get(5, TimeUnit.SECONDS))
                .hasCauseInstanceOf(java.util.ConcurrentModificationException.class);
        }
        assertThat(fast.history(alice, conversationId)).extracting(JdbcMdsConversationStore.Turn::question)
            .containsExactly("fast");
    }

    @Test
    void deleteAndExpiryRemoveTranscriptAndPreventStaleRevisionFromReturning() {
        var clock = Clock.fixed(Instant.parse("2026-11-22T00:00:00Z"), ZoneOffset.UTC);
        var store = open("lifecycle", Duration.ofDays(90), clock);
        var snapshot = store.open(alice, conversationId);
        store.append(alice, conversationId, snapshot.generation(), snapshot.revision(), "question", "answer");
        store.delete(alice, conversationId);

        assertThat(store.history(alice, conversationId)).isEmpty();
        var recreated = store.open(alice, conversationId);
        assertThatThrownBy(
                () -> store.append(alice, conversationId, snapshot.generation(), snapshot.revision(), "stale", "stale"))
            .isInstanceOf(java.util.ConcurrentModificationException.class);
        store.append(alice, conversationId, recreated.generation(), recreated.revision(), "fresh", "fresh answer");

        var secondId = "00000000-0000-4000-8000-000000000003";
        var second = store.open(alice, secondId);
        store.append(alice, secondId, second.generation(), second.revision(), "another", "answer");
        assertThat(store.deleteAll(alice)).isEqualTo(2);
        assertThat(store.list(alice)).isEmpty();

        var expiringId = "00000000-0000-4000-8000-000000000002";
        var expiring = store.open(alice, expiringId);
        store.append(alice, expiringId, expiring.generation(), expiring.revision(), "old", "old");
        var afterRetention = open("lifecycle", Duration.ofDays(90),
                Clock.fixed(Instant.parse("2027-02-21T00:00:00Z"), ZoneOffset.UTC));
        afterRetention.purgeExpired();
        assertThat(afterRetention.history(alice, expiringId)).isEmpty();
    }

    @Test
    void upgradesAnExistingConversationTableBeforeOpeningNewSessions() {
        var dataSource = new DriverManagerDataSource("jdbc:h2:file:" + directory.resolve("upgrade").toAbsolutePath(),
                "sa", "");
        new JdbcTemplate(dataSource).execute("""
                CREATE TABLE MDS_ASSISTANT_CONVERSATION (
                    owner_id VARCHAR(64) NOT NULL,
                    conversation_id VARCHAR(36) NOT NULL,
                    revision BIGINT NOT NULL,
                    title VARCHAR(500),
                    created_at TIMESTAMP NOT NULL,
                    updated_at TIMESTAMP NOT NULL,
                    expires_at TIMESTAMP NOT NULL,
                    PRIMARY KEY (owner_id, conversation_id))
                """);

        var store = new JdbcMdsConversationStore(dataSource, Duration.ofDays(90), Clock.systemUTC());
        var snapshot = store.open(alice, conversationId);

        assertThat(snapshot.generation()).isNotBlank().isNotEqualTo("legacy");
        store.append(alice, conversationId, snapshot.generation(), snapshot.revision(), "question", "answer");
        assertThat(store.history(alice, conversationId)).hasSize(1);
    }

    private JdbcMdsConversationStore open(String name) {
        return open(name, Duration.ofDays(90), Clock.systemUTC());
    }

    private JdbcMdsConversationStore open(String name, Duration retention, Clock clock) {
        var url = "jdbc:h2:file:" + directory.resolve(name).toAbsolutePath();
        return new JdbcMdsConversationStore(new DriverManagerDataSource(url, "sa", ""), retention, clock);
    }

}
