package quick.start.boot.agentplatform.sample.ruoyi;

import quick.start.boot.agentplatform.core.EvidenceRecord;
import quick.start.boot.agentplatform.mcp.LocalDelegationStore;
import quick.start.boot.agentplatform.springai.AgentExecutionException;
import quick.start.boot.agentplatform.springai.AgentRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import io.modelcontextprotocol.spec.McpSchema;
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
        try (var model = new McpAgentProbe("business__ruoyi_list_departments", "{}")) {
            var answer = model.managedAnswer(port, System.getenv("RUOYI_MCP_TOKEN"), "ruoyi_list_departments",
                    System.getenv("MCP_SUBJECT_ID"));
            assertThat(answer.executionId()).isNotBlank();
            assertThat(answer.evidence()).singleElement()
                .satisfies(evidence -> assertThat(evidence.status()).isEqualTo(EvidenceRecord.Status.SUCCEEDED));
            assertThat(model.requests).hasSize(2);
            assertThat(answer.answer()).contains("departments", "total", "truncated");
            System.out.println("RuoYi REST -> MCP -> Agent verified; executionId=" + answer.executionId());
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "RUOYI_LIVE_PERMISSION_FIXTURES", matches = "true")
    void ordinaryUsersKeepTheirRealDepartmentAndPermissionBoundaries() throws Exception {
        var json = new tools.jackson.databind.ObjectMapper();
        var entries = json.readTree(java.nio.file.Path.of(System.getenv("MCP_DELEGATIONS_FILE")).toFile());
        var adminEntry = java.util.stream.StreamSupport.stream(entries.spliterator(), false)
            .filter(entry -> entry.path("tokenHash")
                .asString()
                .equals(LocalDelegationStore.tokenHash(System.getenv("RUOYI_MCP_TOKEN"))))
            .findFirst()
            .orElseThrow();
        var file = java.nio.file.Files.createTempFile("ruoyi-live-permissions-", ".json");
        try (var users = new RuoyiLiveUsers(System.getenv("RUOYI_BASE_URL"), adminEntry)) {
            var departments = users.departments();
            String allowedId = departments.get(departments.size() - 1).path("deptId").asString();
            String outsideId = departments.get(0).path("deptId").asString();
            String scopedToken = java.util.UUID.randomUUID().toString();
            String deniedToken = java.util.UUID.randomUUID().toString();
            json.writeValue(file.toFile(),
                    java.util.List.of(
                            users.create(allowedId, true, adminEntry.path("headers").path("clientid").asString(),
                                    scopedToken),
                            users.create(allowedId, false, adminEntry.path("headers").path("clientid").asString(),
                                    deniedToken)));
            try (var application = new SpringApplicationBuilder(RuoyiMcpAdapterApplication.class).run("--server.port=0",
                    "--agent.platform.mcp.adapter.delegations-file=" + file)) {
                int isolatedPort = ((WebServerApplicationContext) application).getWebServer().getPort();
                try (var client = McpAgentProbe.connect(isolatedPort, scopedToken);
                        var denied = McpAgentProbe.connect(isolatedPort, deniedToken);
                        var model = new McpAgentProbe("ruoyi_list_departments", "{}")) {
                    var answer = model.agent(client, "ruoyi_list_departments").answer(AgentRequest.of("查询部门"));
                    assertThat(answer.answer()).contains(allowedId).doesNotContain(outsideId);
                    assertThat(client
                        .callTool(McpSchema.CallToolRequest.builder("ruoyi_get_department")
                            .arguments(java.util.Map.of("deptId", Long.parseLong(outsideId)))
                            .build())
                        .isError()).isTrue();
                    assertThat(denied
                        .callTool(McpSchema.CallToolRequest.builder("ruoyi_list_departments")
                            .arguments(java.util.Map.of())
                            .build())
                        .isError()).isTrue();
                }
            }
        }
        finally {
            java.nio.file.Files.deleteIfExists(file);
        }
    }

    @Test
    void realBusinessAuthenticationCannotBeBypassedThroughMcp() throws Exception {
        var json = new tools.jackson.databind.ObjectMapper();
        var entries = json.readTree(java.nio.file.Path.of(System.getenv("MCP_DELEGATIONS_FILE")).toFile());
        for (var entry : entries) {
            ((tools.jackson.databind.node.ObjectNode) entry.path("headers")).put("clientid", "invalid-sample-client");
        }
        var deniedFile = java.nio.file.Files.createTempFile("ruoyi-live-denied-", ".json");
        deniedFile.toFile().deleteOnExit();
        json.writeValue(deniedFile.toFile(), entries);
        try (var application = new SpringApplicationBuilder(RuoyiMcpAdapterApplication.class).run("--server.port=0",
                "--agent.platform.mcp.adapter.delegations-file=" + deniedFile)) {
            int deniedPort = ((WebServerApplicationContext) application).getWebServer().getPort();
            try (var client = McpAgentProbe.connect(deniedPort, System.getenv("RUOYI_MCP_TOKEN"));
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
