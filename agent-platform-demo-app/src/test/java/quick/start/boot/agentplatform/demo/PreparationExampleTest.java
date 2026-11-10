package quick.start.boot.agentplatform.demo;

import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class PreparationExampleTest {

    @Test
    void runsTheOfflinePreparationExample() {
        String output = PreparedAgentExample.run();
        System.out.println(output);
        assertThat(output).isEqualTo("system=Use permitted references; tools=[lookup]");
    }

}
