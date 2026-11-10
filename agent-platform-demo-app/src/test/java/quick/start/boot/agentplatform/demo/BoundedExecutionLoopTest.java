package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.core.BoundedExecutionLoop;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class BoundedExecutionLoopTest {

    @Test
    void enforcesTheLimitBeforePreparingAnExtraRound() {
        List<String> steps = new ArrayList<>();
        var result = BoundedExecutionLoop.run(1, () -> false, round -> {
            steps.add("execute:" + round);
            return round;
        }, new BoundedExecutionLoop.Continuation<Integer>() {
            public boolean shouldContinue(int round, Integer value) {
                return true;
            }

            public void prepareNext(int next, Integer value) {
                steps.add("prepare:" + next);
            }
        });
        assertThat(result.reason()).isEqualTo(BoundedExecutionLoop.StopReason.LIMIT_REACHED);
        assertThat(result.executedRounds()).isEqualTo(2);
        assertThat(steps).containsExactly("execute:0", "prepare:1", "execute:1");
    }

    @Test
    void cancellationDuringDecisionPreventsPreparation() {
        var cancelled = new AtomicBoolean();
        var result = BoundedExecutionLoop.run(3, cancelled::get, round -> round,
                new BoundedExecutionLoop.Continuation<Integer>() {
                    public boolean shouldContinue(int round, Integer value) {
                        cancelled.set(true);
                        return true;
                    }

                    public void prepareNext(int next, Integer value) {
                        fail("cancelled preparation");
                    }
                });
        assertThat(result.reason()).isEqualTo(BoundedExecutionLoop.StopReason.CANCELLED);
        assertThat(result.executedRounds()).isEqualTo(1);
    }

    @Test
    void preparationFailurePropagatesWithoutStartingAnotherRound() {
        List<Integer> rounds = new ArrayList<>();
        assertThatThrownBy(() -> BoundedExecutionLoop.run(3, () -> false, round -> {
            rounds.add(round);
            return round;
        }, new BoundedExecutionLoop.Continuation<Integer>() {
            public boolean shouldContinue(int round, Integer value) {
                return true;
            }

            public void prepareNext(int next, Integer value) {
                throw new IllegalStateException("persistence failed");
            }
        })).isInstanceOf(IllegalStateException.class).hasMessage("persistence failed");
        assertThat(rounds).containsExactly(0);
    }

    @Test
    void handlesCompletedAndInitiallyCancelledSessions() {
        var policy = new BoundedExecutionLoop.Continuation<Integer>() {
            public boolean shouldContinue(int round, Integer value) {
                return false;
            }

            public void prepareNext(int next, Integer value) {
                fail("unexpected preparation");
            }
        };
        assertThat(BoundedExecutionLoop.run(0, () -> false, round -> round, policy))
            .isEqualTo(new BoundedExecutionLoop.Result(1, BoundedExecutionLoop.StopReason.COMPLETED));
        assertThat(BoundedExecutionLoop.run(1, () -> true, round -> {
            throw new AssertionError();
        }, policy)).isEqualTo(new BoundedExecutionLoop.Result(0, BoundedExecutionLoop.StopReason.CANCELLED));
    }

}
