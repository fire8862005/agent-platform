package quick.start.boot.agentplatform.demo;

import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class PreparationExampleTest {

    @Test
    void runsTheOfflinePreparationExample() {
        String output = PreparedAgentExample.run();
        System.out.println(output);
        assertThat(output).isEqualTo(
                "system=Use permitted references; tools=[lookup]; user=Find a reference\nreference: a local note");
    }

    @Test
    void trustedPermissionDoesNotDependOnQuestionVocabulary() {
        assertThat(PreparedAgentExample.run("请查阅可用资料", true)).contains("tools=[lookup]",
                "user=请查阅可用资料\nreference: a local note");
        assertThat(PreparedAgentExample.run("Find a reference", false))
            .isEqualTo("system=Use permitted references; tools=[]; user=Find a reference");
    }

}
