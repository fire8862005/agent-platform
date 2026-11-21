package quick.start.boot.agentplatform.core;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AgentQueryResultTest {

    @Test
    void keepsAStableImmutableResultShape() {
        var rows = new ArrayList<>(List.of("row-1"));

        var result = new AgentQueryResult<>(4, rows, "mds:flow-search");
        rows.add("row-2");

        assertThat(result.total()).isEqualTo(4);
        assertThat(result.rows()).containsExactly("row-1");
        assertThat(result.source()).isEqualTo("mds:flow-search");
        assertThat(result.capability()).isEqualTo("generic.query");
        assertThat(result.displayMode()).isEqualTo("table");
        assertThatThrownBy(() -> result.rows().add("row-3")).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void rejectsInconsistentOrUntraceableResults() {
        assertThatThrownBy(() -> new AgentQueryResult<>(-1, List.of(), "source"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AgentQueryResult<>(0, List.of("row"), "source"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AgentQueryResult<>(0, List.of(), " "))
            .isInstanceOf(IllegalArgumentException.class);
    }

}
