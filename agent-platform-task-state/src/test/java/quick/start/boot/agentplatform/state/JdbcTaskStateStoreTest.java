package quick.start.boot.agentplatform.state;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import static org.assertj.core.api.Assertions.*;

class JdbcTaskStateStoreTest {

    @TempDir
    Path directory;

    private final TaskKey key = new TaskKey("tenant-a", "alice", "flight-1");

    @Test
    void reloadsConfirmedConstraintsAndMakesRepeatedCreationIdempotent() {
        var first = open("restart");
        assertThat(first.create(key, new Constraints("Shanghai", 1800)).version()).isZero();
        var changed = first.save(key, new StateUpdate<>(0, new Constraints("Beijing", 2000)));
        var restarted = open("restart");
        assertThat(restarted.load(key)).isEqualTo(changed);
        assertThat(restarted.create(key, new Constraints("wrong", 1))).isEqualTo(changed);
        assertThatThrownBy(() -> restarted.save(key, new StateUpdate<>(0, new Constraints("stale", 1))))
            .isInstanceOf(OptimisticLockingFailureException.class);
        assertThat(restarted.load(key).state().budget()).isEqualTo(2000);
    }

    @Test
    void isolatesTenantSubjectAndTaskWithoutRevealingAnotherOwnersState() {
        var store = open("identity");
        store.create(key, new Constraints("Shanghai", 1800));
        for (var other : List.of(new TaskKey("tenant-b", "alice", "flight-1"),
                new TaskKey("tenant-a", "bob", "flight-1"), new TaskKey("tenant-a", "alice", "flight-2"))) {
            assertThatThrownBy(() -> store.load(other)).isInstanceOf(EmptyResultDataAccessException.class);
            assertThatThrownBy(() -> store.save(other, new StateUpdate<>(0, new Constraints("stolen", 1))))
                .isInstanceOf(OptimisticLockingFailureException.class);
        }
    }

    @Test
    void onlyOneConcurrentWriterCanCommitTheSameVersion() throws Exception {
        var first = open("concurrent");
        var second = open("concurrent");
        first.create(key, new Constraints("Shanghai", 1800));
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var futures = List.of(first, second).stream().map(store -> workers.submit(() -> {
                ready.countDown();
                if (!start.await(5, TimeUnit.SECONDS))
                    throw new AssertionError("test timeout");
                try {
                    store.save(key, new StateUpdate<>(0, new Constraints("Beijing", 2000)));
                    return true;
                }
                catch (OptimisticLockingFailureException expected) {
                    return false;
                }
            })).toList();
            try {
                assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            }
            finally {
                start.countDown();
            }
            assertThat(List.of(futures.get(0).get(5, TimeUnit.SECONDS), futures.get(1).get(5, TimeUnit.SECONDS)))
                .containsExactlyInAnyOrder(true, false);
        }
        assertThat(first.load(key).version()).isEqualTo(1);
    }

    @Test
    void rejectsInvalidIdentityAndVersionsAtTheBoundary() {
        assertThatThrownBy(() -> new TaskKey("", "alice", "task")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TaskKey("tenant", null, "task")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TaskKey("tenant", "alice", "x".repeat(129)))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new StateUpdate<>(-1, "state")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new StateUpdate<>(Long.MAX_VALUE, "state"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TaskSnapshot<>(-1, "state")).isInstanceOf(IllegalArgumentException.class);
    }

    private JdbcTaskStateStore<Constraints> open(String name) {
        var source = new DriverManagerDataSource("jdbc:h2:file:" + directory.resolve(name).toAbsolutePath(), "sa", "");
        new ResourceDatabasePopulator(new ClassPathResource("task-state-schema.sql")).execute(source);
        return new JdbcTaskStateStore<>(new JdbcTemplate(source), new ObjectMapper(), Constraints.class);
    }

    public record Constraints(String destination, int budget) {
    }

    @Test
    void unreadableStateIsRejectedBeforeItCanPoisonTheDatabase() {
        var source = new DriverManagerDataSource("jdbc:h2:file:" + directory.resolve("invalid-codec").toAbsolutePath(),
                "sa", "");
        new ResourceDatabasePopulator(new ClassPathResource("task-state-schema.sql")).execute(source);
        var jdbc = new JdbcTemplate(source);
        var store = new JdbcTaskStateStore<>(jdbc, new ObjectMapper(), Unreadable.class);
        assertThatThrownBy(() -> store.create(key, new Unreadable("required"))).isInstanceOf(RuntimeException.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM AGENT_TASK_STATE", Integer.class)).isZero();
    }

    public record Unreadable(@com.fasterxml.jackson.annotation.JsonIgnore String required) {
        public Unreadable {
            java.util.Objects.requireNonNull(required, "required");
        }
    }

}
