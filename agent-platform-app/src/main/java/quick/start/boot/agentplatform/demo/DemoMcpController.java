package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.demo.config.DemoMcpConfiguration.McpExampleAgent;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import quick.start.boot.agentplatform.mcp.client.McpAgentTools;
import quick.start.boot.agentplatform.springai.AgentClient;
import quick.start.boot.agentplatform.springai.AgentRequest;
import quick.start.boot.agentplatform.web.AgentSseSupport;
import quick.start.boot.agentplatform.web.defaultprotocol.AgentSsePayload;
import reactor.core.publisher.Flux;

/** 仅本机单操作者入口。主体来自服务端配置，请求正文只接收问题。 */
@RestController
@Profile("mcp-example")
@RequestMapping("/api/examples/mcp")
public class DemoMcpController {

    private final AgentClient agent;

    private final McpAgentTools mcp;

    private final Environment environment;

    private final AgentSseSupport sse;

    public DemoMcpController(McpExampleAgent agent, McpAgentTools mcp, Environment environment, AgentSseSupport sse) {
        this.agent = agent.client();
        this.mcp = mcp;
        this.environment = environment;
        this.sse = sse;
    }

    @PostMapping
    public AgentClient.Answer answer(@RequestBody AgentQuestion question) {
        return agent.answer(request(question));
    }

    @PostMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<AgentSsePayload>> stream(@RequestBody AgentQuestion question) {
        return sse.adapt(agent.answerStream(request(question)));
    }

    private AgentRequest request(AgentQuestion question) {
        return AgentRequest.builder(question.message())
            .subjectId(environment.getRequiredProperty("sample.mcp.subject-id"))
            .tenantId(environment.getProperty("sample.mcp.tenant-id", "local"))
            .prepare(mcp.prepare("business"))
            .build();
    }

}
