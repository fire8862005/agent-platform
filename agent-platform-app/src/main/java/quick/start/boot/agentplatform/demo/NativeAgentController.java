package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.springai.AgentClient;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;

@RestController
@RequestMapping("/api/examples")
public class NativeAgentController {

    private final NativeAgentService examples;

    public NativeAgentController(NativeAgentService examples) {
        this.examples = examples;
    }

    @PostMapping("/native/response")
    public ExecutionResult<ChatResponse> response(@RequestBody AgentQuestion question) {
        return examples.response(question.message());
    }

    @PostMapping("/native/entity")
    public ExecutionResult<NativeAgentService.Summary> entity(@RequestBody AgentQuestion question) {
        return examples.entity(question.message());
    }

    @PostMapping(value = "/native/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ChatResponse> stream(@RequestBody AgentQuestion question) {
        return examples.stream(question.message());
    }

    @PostMapping("/tools/selected")
    public ExecutionResult<ChatResponse> selected(@RequestBody AgentQuestion question) {
        return examples.selectedTools(question);
    }

    @PostMapping("/tools/callback")
    public ExecutionResult<ChatResponse> callback(@RequestBody AgentQuestion question) {
        return examples.callback(question.message());
    }

    @PostMapping("/tools/provider")
    public ExecutionResult<ChatResponse> provider(@RequestBody AgentQuestion question) {
        return examples.provider(question.message());
    }

    @PostMapping("/text/configured")
    public AgentClient.Answer configured(@RequestBody NativeAgentService.Conversation question) {
        return examples.configured(question);
    }

}
