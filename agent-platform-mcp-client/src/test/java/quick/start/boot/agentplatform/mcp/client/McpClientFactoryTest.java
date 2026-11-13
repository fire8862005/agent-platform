package quick.start.boot.agentplatform.mcp.client;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import quick.start.boot.agentplatform.springai.AgentExecutionException;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class McpClientFactoryTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(McpClientAutoConfiguration.class))
        .withPropertyValues("agent.platform.mcp.client.enabled=true",
                "agent.platform.mcp.client.connections.business.tools=lookup");

    @Test
    void customToolsBeanDoesNotForceCreationOfDefaultFactory() {
        runner.withBean(McpAgentTools.class, () -> mock(McpAgentTools.class))
            .run(context -> assertThat(context).hasNotFailed()
                .hasSingleBean(McpAgentTools.class)
                .doesNotHaveBean(McpClientFactory.class)
                .doesNotHaveBean(McpTokenResolver.class));
    }

    @Test
    void customFactoryNeedsNoBearerResolverOrHttpUrlAndKeepsDiscoveryAndCleanup() throws Exception {
        try (var server = new McpAgentToolsTest.ProtocolServer()) {
            var created = new AtomicInteger();
            runner
                .withPropertyValues("agent.platform.mcp.client.connections.business.transport=custom",
                        "agent.platform.mcp.client.connections.business.authentication=custom")
                .withBean(McpClientFactory.class, () -> (name, caller, context) -> {
                    assertThat(name).isEqualTo("business");
                    assertThat(caller.tenantId()).isEqualTo("tenant-" + caller.subjectId());
                    created.incrementAndGet();
                    return McpClient
                        .sync(HttpClientStreamableHttpTransport.builder(server.connection().baseUrl().toString())
                            .endpoint("/mcp")
                            .openConnectionOnStartup(false)
                            .addHttpRequestCustomizer((request, method, uri, body, transportContext) -> request
                                .header("X-Enterprise-User", caller.subjectId()))
                            .build())
                        .requestTimeout(Duration.ofSeconds(3))
                        .build();
                })
                .run(context -> {
                    assertThat(context).hasNotFailed()
                        .hasSingleBean(McpClientFactory.class)
                        .doesNotHaveBean(McpTokenResolver.class);
                    assertThat(created).hasValue(0);
                    var tools = context.getBean(McpAgentTools.class);
                    var agent = McpAgentToolsTest.agent(tools);
                    for (String subject : new String[] { "alice", "bob" }) {
                        var answer = agent.answer(McpAgentToolsTest.request(tools, subject, "tenant-" + subject));
                        assertThat(answer.answer()).contains(subject);
                        assertThat(answer.evidence()).hasSize(1);
                    }
                    assertThat(created).hasValue(2);
                    assertThat(server.calls).hasSize(2).allSatisfy(call -> assertThat(call.authorization()).isNull());
                    server.awaitClosed(2);
                });
        }
    }

    @Test
    void factoryFailureClosesRegisteredPartialResourcesAndHidesRawError() {
        var closed = new AtomicInteger();
        runner.withBean(McpClientFactory.class, () -> (name, caller, context) -> {
            context.register(closed::incrementAndGet);
            throw new IllegalStateException("private-factory-response");
        }).run(context -> {
            var tools = context.getBean(McpAgentTools.class);
            assertThatThrownBy(
                    () -> McpAgentToolsTest.agent(tools).answer(McpAgentToolsTest.request(tools, "alice", "tenant-a")))
                .hasStackTraceContaining("stage=CREATE")
                .hasStackTraceContaining("IllegalStateException")
                .hasStackTraceContaining("McpConnectionException")
                .satisfies(error -> assertThat(stack(error)).doesNotContain("private-factory-response"));
            assertThat(closed).hasValue(1);
        });
    }

    @Test
    void initializationFailureClosesCustomClient() {
        var client = mock(McpSyncClient.class);
        when(client.initialize()).thenThrow(new IllegalStateException("private-initialization-response"));
        runner.withBean(McpClientFactory.class, () -> (name, caller, context) -> client).run(context -> {
            var tools = context.getBean(McpAgentTools.class);
            assertThatThrownBy(
                    () -> McpAgentToolsTest.agent(tools).answer(McpAgentToolsTest.request(tools, "alice", "tenant-a")))
                .hasStackTraceContaining("stage=INITIALIZE")
                .satisfies(error -> assertThat(stack(error)).doesNotContain("private-initialization-response"));
            verify(client).close();
        });
    }

    @Test
    void clientReturnedAfterCancellationIsClosedWithoutInitialization() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var client = mock(McpSyncClient.class);
        runner.withBean(McpClientFactory.class, () -> (name, caller, context) -> {
            entered.countDown();
            boolean interrupted = false;
            try {
                while (true) {
                    try {
                        if (!release.await(5, TimeUnit.SECONDS)) {
                            throw new AssertionError("test release timed out");
                        }
                        return client;
                    }
                    catch (InterruptedException error) {
                        interrupted = true;
                    }
                }
            }
            finally {
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        }).run(context -> {
            var tools = context.getBean(McpAgentTools.class);
            var subscription = McpAgentToolsTest.agent(tools)
                .answerStream(McpAgentToolsTest.request(tools, "alice", "tenant-a"))
                .subscribe();
            try {
                assertThat(entered.await(3, TimeUnit.SECONDS)).isTrue();
                subscription.dispose();
                release.countDown();
                org.awaitility.Awaitility.await()
                    .atMost(Duration.ofSeconds(3))
                    .untilAsserted(() -> verify(client).close());
                verify(client, never()).initialize();
            }
            finally {
                release.countDown();
                subscription.dispose();
            }
        });
    }

    private static String stack(Throwable error) {
        var writer = new java.io.StringWriter();
        error.printStackTrace(new java.io.PrintWriter(writer));
        return writer.toString();
    }

    @Test
    void unsupportedModesAndUnknownPropertiesFailBeforeNetworkUseWithActionableMessages() {
        runner.withPropertyValues("agent.platform.mcp.client.connections.business.transport=stdio")
            .run(context -> assertThat(context).hasFailed()
                .getFailure()
                .hasStackTraceContaining("McpClientFactory")
                .hasStackTraceContaining("streamable-http"));
        runner.withPropertyValues("agent.platform.mcp.client.connections.business.authentication=api-key")
            .run(context -> assertThat(context).hasFailed()
                .getFailure()
                .hasStackTraceContaining("McpClientFactory")
                .hasStackTraceContaining("bearer"));
        runner
            .withPropertyValues("agent.platform.mcp.client.connections.business.base-url=https://business.example",
                    "agent.platform.mcp.client.connections.business.transprot=stdio")
            .withBean(McpTokenResolver.class, () -> (name, caller) -> {
                throw new AssertionError();
            })
            .run(context -> assertThat(context).hasFailed().getFailure().hasStackTraceContaining("transprot"));
    }

    @Test
    void nullOrAlreadyInitializedClientFailsInCreatePhaseAndOwnedClientIsClosed() {
        for (boolean returnsNull : new boolean[] { true, false }) {
            var client = mock(McpSyncClient.class);
            when(client.isInitialized()).thenReturn(true);
            runner.withBean(McpClientFactory.class, () -> (name, caller, context) -> returnsNull ? null : client)
                .run(context -> {
                    var tools = context.getBean(McpAgentTools.class);
                    assertThatThrownBy(() -> McpAgentToolsTest.agent(tools)
                        .answer(McpAgentToolsTest.request(tools, "alice", "tenant-a")))
                        .isInstanceOf(AgentExecutionException.class)
                        .hasStackTraceContaining("stage=CREATE");
                    if (!returnsNull) {
                        verify(client).close();
                        verify(client, never()).initialize();
                    }
                });
        }
    }

}
