package quick.start.boot.agentplatform.demo;

import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class ParallelExampleTest {

    @Test
    void runsTwoRoundsWithSharedScopeAndParallelDelegation() {
        assertThat(ParallelAgentExample.run()).isEqualTo("rounds=2; results=[[first, second], [first, second]]");
    }

}
