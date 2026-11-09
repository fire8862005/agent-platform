package com.example.agentplatform.sample.ruoyi;

import com.example.agentplatform.core.EvidenceRecord;
import com.example.agentplatform.springai.AgentExecutionException;
import com.example.agentplatform.springai.AgentRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.context.WebServerApplicationContext;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 指向真实普通 RuoYi HTTP 服务；仅模型使用固定协议响应，无模型密钥要求。 */
@EnabledIfEnvironmentVariable(named = "RUOYI_BASE_URL", matches = ".+")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class RuoyiLiveIntegrationTest {

    @LocalServerPort
    int port;

    @Test
    void agentQueriesRealRuoyiDepartmentApiThroughMcp() throws Exception {
        try (var client = McpAgentProbe.connect(port); var model = new McpAgentProbe("ruoyi_list_departments", "{}")) {
            var answer = model.agent(client, "ruoyi_list_departments").answer(AgentRequest.of("查询我有权访问的部门"));
            assertThat(answer.executionId()).isNotBlank();
            assertThat(answer.evidence()).singleElement()
                .satisfies(evidence -> assertThat(evidence.status()).isEqualTo(EvidenceRecord.Status.SUCCEEDED));
            assertThat(model.requests).hasSize(2);
            assertThat(answer.answer()).contains("departments", "total", "truncated");
            System.out.println("RuoYi REST -> MCP -> Agent verified; executionId=" + answer.executionId());
        }
    }

    @Test
    void realBusinessAuthenticationCannotBeBypassedThroughMcp() throws Exception {
        try (var application = new SpringApplicationBuilder(RuoyiMcpAdapterApplication.class).run("--server.port=0",
                "--sample.ruoyi.client-id=invalid-sample-client")) {
            int deniedPort = ((WebServerApplicationContext) application).getWebServer().getPort();
            try (var client = McpAgentProbe.connect(deniedPort);
                    var model = new McpAgentProbe("ruoyi_list_departments", "{}")) {
                assertThatThrownBy(() -> model.agent(client, "ruoyi_list_departments").answer(AgentRequest.of("查询部门")))
                    .isInstanceOfSatisfying(AgentExecutionException.class, error -> {
                        assertThat(error.executionId()).isNotBlank();
                        assertThat(error.evidence()).singleElement()
                            .satisfies(
                                    evidence -> assertThat(evidence.status()).isEqualTo(EvidenceRecord.Status.FAILED));
                    });
            }
        }
    }

}
