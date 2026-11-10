package quick.start.boot.agentplatform.mcp.client;

import java.net.URI;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import quick.start.boot.agentplatform.springai.AgentToolResolver;
import static org.assertj.core.api.Assertions.*;

class McpClientConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(McpClientAutoConfiguration.class));

    @Test
    void optInRequiresResolverAndNeverConnectsDuringStartupOrReplacesDefaultToolResolver() {
        runner.run(context -> assertThat(context).doesNotHaveBean(McpAgentTools.class));
        runner.withPropertyValues("agent.platform.mcp.client.enabled=true")
            .run(context -> assertThat(context).hasFailed());
        runner
            .withPropertyValues("agent.platform.mcp.client.enabled=true",
                    "agent.platform.mcp.client.connections.business.base-url=http://127.0.0.1:1",
                    "agent.platform.mcp.client.connections.business.tools=lookup")
            .withBean(McpTokenResolver.class, () -> (name, caller) -> {
                throw new AssertionError("Must not resolve at startup");
            })
            .run(context -> {
                assertThat(context).hasNotFailed()
                    .hasSingleBean(McpAgentTools.class)
                    .doesNotHaveBean(AgentToolResolver.class);
                var connection = context.getBean(McpClientProperties.class).connections().get("business");
                assertThat(connection.endpoint()).isEqualTo("/mcp");
                assertThat(connection.metadataKeys()).isEmpty();
                assertThat(connection.requestTimeout()).isEqualTo(Duration.ofSeconds(10));
            });
    }

    @Test
    void remoteHttpAndCredentialBearingOriginsAndUnsafePathsAreRejected() {
        for (String origin : Set.of("http://business.example", "https://user:password@example.com",
                "https://example.com?token=secret", "https://example.com/path")) {
            assertThatThrownBy(() -> connection(origin, "/mcp", Set.of("lookup")))
                .isInstanceOf(IllegalArgumentException.class);
        }
        for (String endpoint : Set.of("//other.example/mcp", "/mcp?token=secret", "/mcp#fragment", "/\\other")) {
            assertThatThrownBy(() -> connection("https://business.example", endpoint, Set.of("lookup")))
                .isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> connection("https://business.example", "/mcp", Set.of()))
            .isInstanceOf(IllegalArgumentException.class);
        assertThat(connection("https://business.example", "/tools/mcp", Set.of("lookup")).baseUrl())
            .hasHost("business.example");
    }

    @Test
    void invalidTimeoutsAndAmbiguousConnectionNamesFailAtStartup() {
        for (String timeout : Set.of("0s", "-1s")) {
            runner
                .withPropertyValues("agent.platform.mcp.client.enabled=true",
                        "agent.platform.mcp.client.connections.business.base-url=https://business.example",
                        "agent.platform.mcp.client.connections.business.tools=lookup",
                        "agent.platform.mcp.client.connections.business.connect-timeout=" + timeout)
                .withBean(McpTokenResolver.class, () -> (name, caller) -> {
                    throw new AssertionError();
                })
                .run(context -> assertThat(context).hasFailed());
        }
        assertThatThrownBy(() -> new McpClientProperties(
                java.util.Map.of("business__other", connection("https://business.example", "/mcp", Set.of("lookup")))))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new McpClientProperties.Connection(URI.create("https://business.example"), "/mcp",
                null, Duration.ofSeconds(2), Set.of("lookup"), Set.of()))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void tokensCannotInjectHeadersOrLeakInDiagnosticsAndExpiryBlocksEveryOutboundRequest() throws Exception {
        assertThatThrownBy(() -> new McpAccessToken("token\r\nX-Injected: yes", Instant.now().plusSeconds(60)))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageNotContaining("Injected");
        assertThatThrownBy(() -> new McpAccessToken("expired-secret", Instant.now().minusSeconds(1)))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageNotContaining("secret");
        var expiry = Instant.now().plusMillis(150);
        var token = new McpAccessToken("sensitive-token", expiry);
        assertThat(token.toString()).doesNotContain("sensitive-token");
        var request = HttpRequest.newBuilder(URI.create("https://business.example"));
        token.authorize(request);
        assertThat(request.build().headers().firstValue("Authorization")).contains("Bearer sensitive-token");
        org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(2)).until(() -> Instant.now().isAfter(expiry));
        assertThatThrownBy(() -> token.authorize(request)).isInstanceOf(IllegalStateException.class);
    }

    private static McpClientProperties.Connection connection(String origin, String endpoint, Set<String> tools) {
        var connection = new McpClientProperties.Connection(URI.create(origin), endpoint, Duration.ofSeconds(1),
                Duration.ofSeconds(2), tools, Set.of());
        new DefaultMcpClientFactory(new McpClientProperties(java.util.Map.of("business", connection)),
                (name, caller) -> {
                    throw new AssertionError();
                });
        return connection;
    }

}
