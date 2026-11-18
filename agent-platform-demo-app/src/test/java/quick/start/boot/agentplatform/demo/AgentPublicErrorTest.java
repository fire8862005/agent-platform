package quick.start.boot.agentplatform.demo;

import java.time.Duration;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import quick.start.boot.agentplatform.core.EvidenceRecord;
import quick.start.boot.agentplatform.core.ToolEvidence;
import quick.start.boot.agentplatform.springai.AgentExecutionException;
import quick.start.boot.agentplatform.springai.AgentOutputConversionException;
import quick.start.boot.agentplatform.web.AgentSseSupport;
import quick.start.boot.agentplatform.web.config.AgentSseProperties;
import quick.start.boot.agentplatform.web.defaultprotocol.AgentSsePayload;
import reactor.core.publisher.Flux;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AgentPublicErrorTest {

    @Test
    void httpAndDefaultSseExposeTheSameSafeFailureFields() throws Exception {
        var evidence = new ToolEvidence("lookup", ToolEvidence.CALLBACK_SOURCE, Map.of("key", "private argument"),
                "private result", EvidenceRecord.Status.SUCCEEDED, Instant.EPOCH, 1);
        var failure = new AgentExecutionException("execution-format", List.of(evidence),
                mock(AgentOutputConversionException.class));
        var mvc = MockMvcBuilders.standaloneSetup(new FailingEndpoint(failure))
            .setControllerAdvice(new ApiExceptionHandler())
            .build();
        var json = new ObjectMapper();

        var http = mvc.perform(get("/failure"))
            .andExpect(status().isInternalServerError())
            .andReturn()
            .getResponse()
            .getContentAsString(StandardCharsets.UTF_8);
        var request = mvc.perform(get("/failure-stream")).andReturn();
        var sse = mvc.perform(asyncDispatch(request))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString(StandardCharsets.UTF_8);
        assertThat(sse).contains("event:error");
        var event = json.readTree(sse.lines()
            .filter(line -> line.startsWith("data:"))
            .map(line -> line.substring(5))
            .findFirst()
            .orElseThrow());
        var problem = json.readTree(http);
        assertThat(problem.path("code").asString()).isEqualTo("OUTPUT_CONVERSION_FAILED");
        assertThat(event.path("code")).isEqualTo(problem.path("code"));
        assertThat(event.path("notice").asString()).isNotBlank().isEqualTo(problem.path("notice").asString());
        assertThat(problem.path("executionId").asString()).isEqualTo("execution-format");
        assertThat(event.path("executionId")).isEqualTo(problem.path("executionId"));
        assertThat(failure.evidence()).containsExactly(evidence);
        assertThat(List.of(http, sse))
            .allSatisfy(body -> assertThat(body).doesNotContain("\"evidence\"", "private argument", "private result"));
    }

    @RestController
    record FailingEndpoint(AgentExecutionException failure) {

        @GetMapping("/failure")
        void fail() {
            throw failure;
        }

        @GetMapping(value = "/failure-stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
        Flux<ServerSentEvent<AgentSsePayload>> failStream() {
            return new AgentSseSupport(new AgentSseProperties(Duration.ZERO)).adapt(Flux.error(failure));
        }

    }

}
