package quick.start.boot.agentplatform.demo;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import quick.start.boot.agentplatform.core.ToolEvidence;
import quick.start.boot.agentplatform.springai.AgentContentFormat;
import quick.start.boot.agentplatform.springai.AgentExecutionException;
import quick.start.boot.agentplatform.web.defaultprotocol.AgentSsePayload;
import static org.assertj.core.api.Assertions.assertThat;

class BookingSseEventMapperTest {

    @Test
    void mapsMalformedModelProposalToBusinessNoticeWithoutExposingEvidence() {
        var evidence = new ToolEvidence("amend_booking_constraints", ToolEvidence.CALLBACK_SOURCE,
                Map.of("date", "下周五"),
                Map.of("status", "rejected", "code", "INVALID_PROPOSAL", "reason", "invalid proposal JSON"),
                quick.start.boot.agentplatform.core.EvidenceRecord.Status.SUCCEEDED,
                Instant.parse("2030-01-01T00:00:00Z"), 3);
        var error = new AgentExecutionException("execution-1", List.of(evidence),
                new IllegalArgumentException("internal"));

        var event = new BookingSseEventMapper().mapError(error, "fallback");

        assertThat(event.event()).isEqualTo("error");
        AgentSsePayload payload = event.data();
        assertThat(payload.notice()).contains("模型未按结构化补丁格式提交", "以任务状态为准").doesNotContain("未变更");
        assertThat(error.evidence()).containsExactly(evidence);
        assertThat(payload.toString()).doesNotContain("evidence", "下周五", "模型提议格式无效");
        assertThat(payload.format()).isEqualTo(AgentContentFormat.PLAIN_TEXT);
    }

    @Test
    void wordingCannotImpersonateAProtocolFailure() {
        var evidence = new ToolEvidence("amend_booking_constraints", ToolEvidence.CALLBACK_SOURCE, Map.of(),
                Map.of("status", "rejected", "code", "INVALID_VALUE", "reason", "模型提议格式无效"),
                quick.start.boot.agentplatform.core.EvidenceRecord.Status.SUCCEEDED, Instant.EPOCH, 0);
        var error = new AgentExecutionException("execution-wording", List.of(evidence), new IllegalStateException());
        assertThat(new BookingSseEventMapper().mapError(error, "fallback").data().notice())
            .doesNotContain("模型未按结构化补丁格式提交");
    }

    @Test
    void mapsUnknownFailureToGenericBookingNoticeWithoutExposingEvidence() {
        var error = new AgentExecutionException("execution-2", List.of(), new IllegalStateException("internal"));

        var event = new BookingSseEventMapper().mapError(error, "fallback");

        assertThat(event.data().notice()).contains("订票请求未完成", "以任务状态为准").doesNotContain("未变更", "重试");
        assertThat(event.data().toString()).doesNotContain("evidence");
    }

}
