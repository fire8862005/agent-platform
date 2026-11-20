package quick.start.boot.agentplatform.demo;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import quick.start.boot.agentplatform.core.EvidenceRecord;
import quick.start.boot.agentplatform.core.ToolEvidence;
import quick.start.boot.agentplatform.springai.AgentClient;
import quick.start.boot.agentplatform.springai.AgentExecutionException;
import quick.start.boot.agentplatform.springai.AgentStreamEvent;
import quick.start.boot.agentplatform.springai.AnswerEvidenceStatus;
import static org.assertj.core.api.Assertions.assertThat;

class DemoSseEventMapperTest {

    @Test
    void projectsCompletionAndFailureWithoutExposingEvidence() {
        var evidence = new ToolEvidence("private-tool", ToolEvidence.CALLBACK_SOURCE, Map.of(),
                Map.of("private-tool-output", "sensitive"), EvidenceRecord.Status.SUCCEEDED,
                Instant.parse("2030-01-01T00:00:00Z"), 1);
        var answer = new AgentClient.Answer("用户可见答复", AnswerEvidenceStatus.TOOL_RESULT_AVAILABLE, "审核完成。",
                List.of(evidence), "execution-1");
        var mapper = new DemoSseEventMapper();

        var complete = mapper.map(new AgentStreamEvent.Complete(answer));
        var failure = mapper.mapError(new AgentExecutionException("execution-2", List.of(evidence),
                new IllegalStateException("private cause")), "fallback");

        assertThat(complete.event()).isEqualTo(DemoSseEventNames.FINISHED);
        assertThat(complete.data().value()).isEqualTo(new DemoSseEventMapper.BusinessResult("用户可见答复", "execution-1"));
        assertThat(complete.data().toString()).doesNotContain("private-tool-output", "evidence");
        assertThat(failure.event()).isEqualTo(DemoSseEventNames.PROBLEM);
        assertThat(failure.data().requestId()).isEqualTo("execution-2");
        assertThat(failure.data().value())
            .isEqualTo(new DemoSseEventMapper.BusinessFailure(DemoSseMessages.EXECUTION_FAILED));
        assertThat(failure.data().toString()).doesNotContain("private-tool-output", "evidence", "private cause");
    }

}
