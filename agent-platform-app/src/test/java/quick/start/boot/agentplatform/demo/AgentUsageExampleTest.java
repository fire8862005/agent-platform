package quick.start.boot.agentplatform.demo;

import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class AgentUsageExampleTest {

    @Test
    void distinguishesUnreportedUsageFromZeroAndDoesNotSumStreamingSnapshots() {
        var reports = AgentUsageExample.run();
        assertThat(reports).extracting(AgentUsageExample.Report::executionId)
            .hasSize(3)
            .allMatch(id -> id != null && !id.isBlank())
            .doesNotHaveDuplicates();
        assertThat(reports.get(0).usage()).isEmpty();
        assertThat(reports.get(1).usage()).contains(new AgentUsageExample.Counts(0, 0, 0));
        assertThat(reports.get(2).usage()).contains(new AgentUsageExample.Counts(9, 4, 13));
    }

}
