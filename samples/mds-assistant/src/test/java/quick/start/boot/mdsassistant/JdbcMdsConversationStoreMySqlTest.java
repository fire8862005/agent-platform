package quick.start.boot.mdsassistant;

import java.time.Clock;
import java.time.Duration;
import java.util.ConcurrentModificationException;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JdbcMdsConversationStoreMySqlTest {

    @Test
    @EnabledIfEnvironmentVariable(named = "MDS_TEST_MYSQL_URL", matches = "jdbc:mysql:.*_test(?:\\?.*)?$")
    void persistsAcrossRestartSeparatesOwnersAndRejectsStaleWriters() {
        var url = System.getenv("MDS_TEST_MYSQL_URL");
        var username = System.getenv().getOrDefault("MDS_TEST_MYSQL_USERNAME", "root");
        var password = System.getenv().getOrDefault("MDS_TEST_MYSQL_PASSWORD", "");
        var dataSource = new DriverManagerDataSource(url, username, password);
        var owner = new JdbcMdsConversationStore.Owner("https://maxkey.example/issuer", UUID.randomUUID().toString());
        var otherOwner = new JdbcMdsConversationStore.Owner(owner.issuer(), UUID.randomUUID().toString());
        var conversationId = UUID.randomUUID().toString();
        var store = new JdbcMdsConversationStore(dataSource, Duration.ofDays(90), Clock.systemUTC());

        try {
            var initial = store.open(owner, conversationId);
            var stale = store.open(owner, conversationId);
            store.append(owner, conversationId, initial.generation(), initial.revision(), "question", "answer");

            var restarted = new JdbcMdsConversationStore(dataSource, Duration.ofDays(90), Clock.systemUTC());

            assertThat(restarted.history(owner, conversationId)).extracting(JdbcMdsConversationStore.Turn::question)
                .containsExactly("question");
            assertThat(restarted.history(otherOwner, conversationId)).isEmpty();
            assertThatThrownBy(() -> restarted.append(owner, conversationId, stale.generation(), stale.revision(),
                    "stale question", "stale answer"))
                .isInstanceOf(ConcurrentModificationException.class);
        }
        finally {
            store.delete(owner, conversationId);
        }
    }

}
