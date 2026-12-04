package quick.start.boot.mdsassistant;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import com.sun.net.httpserver.HttpServer;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema;
import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.RestClient;
import quick.start.boot.agentplatform.mcp.BusinessCredentials;
import quick.start.boot.agentplatform.mcp.McpRequestAuthenticator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Stage 0 端到端 MCP-only 垂直切片测试：不装配内部 Web Planner / Ollama / Embedding，仅通过真实 Streamable
 * HTTP MCP 协议验证认证先于分发、2 个固定暴露工具（equipment.master + flow.step.overview）、未暴露能力拦截与延迟 MDS
 * 凭据隔离。
 */
@SpringBootTest(classes = MdsMcpVerticalSliceTest.McpOnlyApp.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = { "mds.mcp.enabled=true", "spring.ai.mcp.server.enabled=true",
                "spring.ai.mcp.server.protocol=STATELESS", "spring.ai.mcp.server.type=SYNC",
                "agent.platform.mcp.adapter.mode=custom", "agent.platform.mcp.adapter.resource=mds-api" })
class MdsMcpVerticalSliceTest {

    private static HttpServer mdsServer;

    private static final AtomicInteger CREDENTIAL_RESOLUTIONS = new AtomicInteger();

    private static final AtomicInteger MDS_HTTP_CALLS = new AtomicInteger();

    private static final java.util.concurrent.atomic.AtomicReference<BusinessCredentials> EXPIRING_CREDENTIAL = new java.util.concurrent.atomic.AtomicReference<>();

    private static final Set<String> LAST_PERMS = ConcurrentHashMap.newKeySet();

    @LocalServerPort
    int port;

    @Autowired
    ApplicationContext context;

    @Autowired
    io.micrometer.core.instrument.simple.SimpleMeterRegistry meterRegistry;

    @Autowired
    tools.jackson.databind.json.JsonMapper json;

    @BeforeAll
    static void startMockMds() throws Exception {
        mdsServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mdsServer.createContext(MdsQueries.EQUIPMENT_SOURCE, exchange -> {
            MDS_HTTP_CALLS.incrementAndGet();
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            String perm = exchange.getRequestHeaders().getFirst("MPERM_OP_ID");
            if (perm != null) {
                LAST_PERMS.add(perm);
            }
            if (!"Bearer mds-token-alice".equals(auth)) {
                sendJson(exchange, 403, "{\"code\":403,\"message\":\"Forbidden\"}");
                return;
            }
            String reqBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (reqBody.contains("EQP_BOOM")) {
                sendJson(exchange, 500,
                        "{\"error\":\"internal\",\"debug\":\"Bearer LEAK_TOKEN_500\",\"MPERM_OP_ID\":\"LEAK_PERM_500\",\"raw\":\"RAW_INTERNAL_SECRET\"}");
                return;
            }
            sendJson(exchange, 200,
                    """
                            {"code":0,"body":{"ident":"EQP01","fabIdent":"FAB_S0","eqpKind":"Process","curSetupState":"Deployed"}}
                            """);
        });
        mdsServer.createContext(MdsQueries.DETAIL_SOURCE, exchange -> {
            MDS_HTTP_CALLS.incrementAndGet();
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            if (auth == null || !auth.startsWith("Bearer mds-token-")) {
                sendJson(exchange, 401, "{\"code\":401,\"message\":\"Unauthorized\"}");
                return;
            }
            sendJson(exchange, 200,
                    """
                            {"code":0,"body":{"ident":"FLOW_S0.1","processId":"FLOW_S0","version":"1","description":"Stage0 Flow","procType":"Main","operationList":[{"opeNo":"10","stepIdent":"STEP_A.1"},{"opeNo":"20","stepIdent":"STEP_MISSING.1"}]}}
                            """);
        });
        mdsServer.createContext(MdsQueries.STEP_SOURCE, exchange -> {
            MDS_HTTP_CALLS.incrementAndGet();
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            if ("Bearer mds-token-bob".equals(auth)) {
                sendJson(exchange, 200, "{\"code\":403,\"message\":\"Step permission denied\"}");
                return;
            }
            sendJson(exchange, 200,
                    """
                            {"code":0,"body":[{"ident":"STEP_A.1","stepName":"Litho","capabilityIdent":"CAP_L","stepType":"Main","curSetupState":"Deployed"}]}
                            """);
        });
        mdsServer.start();
    }

    @AfterAll
    static void stopMockMds() {
        if (mdsServer != null) {
            mdsServer.stop(0);
        }
    }

    @DynamicPropertySource
    static void registerMdsUrl(DynamicPropertyRegistry registry) {
        registry.add("mds.base-url", () -> "http://127.0.0.1:" + mdsServer.getAddress().getPort());
    }

    @BeforeEach
    void resetCounters() {
        CREDENTIAL_RESOLUTIONS.set(0);
        MDS_HTTP_CALLS.set(0);
        LAST_PERMS.clear();
        EXPIRING_CREDENTIAL.set(null);
        meterRegistry.clear();
    }

    @Test
    void mcpOnlyContextContainsNoPlannerOrEmbeddingAndRejectsUnauthenticatedBeforeDispatch() throws Exception {
        assertThat(context.getBeansOfType(MdsBusinessQuery.class)).isEmpty();
        assertThat(context.getBeansOfType(org.springframework.ai.embedding.EmbeddingModel.class)).isEmpty();

        assertThat(postMcp(null)).isEqualTo(401);
        assertThat(postMcp("denied")).isEqualTo(403);
        assertThat(CREDENTIAL_RESOLUTIONS).hasValue(0);
        assertThat(MDS_HTTP_CALLS).hasValue(0);
    }

    @Test
    void listsOnlyStage0ToolsWithoutResolvingMdsCredentialsAndRejectsUnexposedToolBeforeCredentials() {
        try (var alice = connect("alice")) {
            var tools = alice.listTools().tools();
            assertThat(tools).extracting(McpSchema.Tool::name)
                .containsExactlyInAnyOrder(MdsCapabilityCatalog.EQUIPMENT_MASTER,
                        MdsCapabilityCatalog.FLOW_STEP_OVERVIEW);
            assertThat(tools.toString()).doesNotContain("mds-token", "MPERM_OP_ID", "Authorization");
            assertThat(CREDENTIAL_RESOLUTIONS).hasValue(0);
            assertThat(MDS_HTTP_CALLS).hasValue(0);

            // Registered in MdsCapabilityCatalog (21 items) but NOT exposed in Stage 0 ->
            // rejected before creds.
            assertThatThrownBy(() -> alice.callTool(
                    McpSchema.CallToolRequest.builder(MdsCapabilityCatalog.FLOW_DETAIL).arguments(Map.of()).build()))
                .isInstanceOf(RuntimeException.class);
            assertThat(CREDENTIAL_RESOLUTIONS).hasValue(0);
            assertThat(MDS_HTTP_CALLS).hasValue(0);
        }
    }

    @Test
    void executesAtomicEquipmentMasterAndCompositeFlowStepOverviewEndToEndWithPerUserCredentials() {
        try (var alice = connect("alice"); var bob = connect("bob")) {
            // 1. Atomic equipment.master for alice (forged _meta ignored)
            var eqpResult = alice.callTool(McpSchema.CallToolRequest.builder(MdsCapabilityCatalog.EQUIPMENT_MASTER)
                .arguments(Map.of("ident", "EQP01"))
                .meta(Map.of("subject", "bob", "Authorization", "Bearer forged"))
                .build());
            assertThat(eqpResult.isError()).isFalse();
            assertThat(eqpResult.content().toString()).contains("EQP01", "FAB_S0")
                .doesNotContain("mds-token-alice", "forged", "Equipment_Search");
            assertThat(LAST_PERMS).contains("Equipment_Search");
            assertThat(CREDENTIAL_RESOLUTIONS).hasValue(1);
            assertThat(MDS_HTTP_CALLS).hasValue(1);

            // 2. Composite flow.step.overview for alice (2-step sequential + missing step
            // projected)
            var compositeResult = alice
                .callTool(McpSchema.CallToolRequest.builder(MdsCapabilityCatalog.FLOW_STEP_OVERVIEW)
                    .arguments(Map.of("ident", "FLOW_S0.1"))
                    .build());
            assertThat(compositeResult.isError()).isFalse();
            assertThat(compositeResult.content().toString())
                .contains("FLOW_S0.1", "STEP_A.1", "Litho", "STEP_MISSING.1")
                .doesNotContain("mds-token-alice");
            assertThat(CREDENTIAL_RESOLUTIONS).hasValue(2);
            assertThat(MDS_HTTP_CALLS).hasValue(3);

            // 3. Composite flow.step.overview for bob -> step 2 returns 403 -> whole plan
            // fails closed with stable JSON error code ACCESS_DENIED
            var deniedComposite = bob
                .callTool(McpSchema.CallToolRequest.builder(MdsCapabilityCatalog.FLOW_STEP_OVERVIEW)
                    .arguments(Map.of("ident", "FLOW_S0.1"))
                    .build());
            assertThat(deniedComposite.isError()).isTrue();
            var deniedText = ((McpSchema.TextContent) deniedComposite.content().getFirst()).text();
            var deniedJson = json.readTree(deniedText);
            assertThat(deniedJson.path("code").asString()).isEqualTo("ACCESS_DENIED");
            assertThat(deniedJson.path("message").asString()).isEqualTo("MDS denied access for the authenticated user");
            assertThat(deniedText).doesNotContain("mds-token-bob", "Stage0 Flow");
            assertThat(CREDENTIAL_RESOLUTIONS).hasValue(3);
            assertThat(MDS_HTTP_CALLS).hasValue(5);

            // 4. Invalid/extra arguments rejected before MDS credentials
            var invalidArgs = alice.callTool(McpSchema.CallToolRequest.builder(MdsCapabilityCatalog.EQUIPMENT_MASTER)
                .arguments(Map.of("ident", "EQP01", "MPERM_OP_ID", "Admin_Override"))
                .build());
            assertThat(invalidArgs.isError()).isTrue();
            assertThat(CREDENTIAL_RESOLUTIONS).hasValue(3);
            assertThat(MDS_HTTP_CALLS).hasValue(5);

            // 5. Downstream HTTP 500 with sensitive markers -> public MCP error content
            // must carry sanitized JSON error code INTERNAL_ERROR
            var boomResult = alice.callTool(McpSchema.CallToolRequest.builder(MdsCapabilityCatalog.EQUIPMENT_MASTER)
                .arguments(Map.of("ident", "EQP_BOOM"))
                .build());
            assertThat(boomResult.isError()).isTrue();
            var boomText = ((McpSchema.TextContent) boomResult.content().getFirst()).text();
            var boomJson = json.readTree(boomText);
            assertThat(boomJson.path("code").asString()).isEqualTo("INTERNAL_ERROR");
            assertThat(boomJson.path("message").asString()).isEqualTo("MDS tool execution failed");
            assertThat(boomText).doesNotContain("LEAK_TOKEN_500", "LEAK_PERM_500", "RAW_INTERNAL_SECRET",
                    "mds-token-alice");

            // 6. Business query metrics are recorded on MCP path with bounded capability
            // tags
            assertThat(meterRegistry.get("mds.assistant.queries")
                .tag("capability", MdsCapabilityCatalog.EQUIPMENT_MASTER)
                .tag("outcome", "succeeded")
                .counter()
                .count()).isEqualTo(1);
            assertThat(meterRegistry.get("mds.assistant.queries")
                .tag("capability", MdsCapabilityCatalog.FLOW_STEP_OVERVIEW)
                .tag("outcome", "succeeded")
                .counter()
                .count()).isEqualTo(1);
            assertThat(meterRegistry.get("mds.assistant.queries")
                .tag("capability", MdsCapabilityCatalog.FLOW_STEP_OVERVIEW)
                .tag("outcome", "denied")
                .counter()
                .count()).isEqualTo(1);
            assertThat(meterRegistry.get("mds.assistant.queries")
                .tag("capability", MdsCapabilityCatalog.EQUIPMENT_MASTER)
                .tag("outcome", "failed")
                .counter()
                .count()).isEqualTo(1);
        }
    }

    @Test
    void credentialExpiringAfterConstructionReturnsJsonErrorBeforeDownstreamRequest() throws Exception {
        Instant expiresAt = Instant.now().plusSeconds(1);
        EXPIRING_CREDENTIAL.set(new BusinessCredentials(Map.of("Authorization", "Bearer mds-token-alice"), expiresAt,
                Set.of("Authorization")));
        try (var expired = connect("expired")) {
            while (!Instant.now().isAfter(expiresAt)) {
                Thread.sleep(5);
            }
            var result = expired.callTool(
                    new McpSchema.CallToolRequest(MdsCapabilityCatalog.EQUIPMENT_MASTER, Map.of("ident", "EQP01")));
            assertThat(result.isError()).isTrue();
            String text = ((McpSchema.TextContent) result.content().getFirst()).text();
            assertThat(json.readTree(text).path("code").asString()).isEqualTo("EXPIRED_MDS_CREDENTIAL");
            assertThat(text).doesNotContain("mds-token-alice", "Bearer", "Authorization");
            assertThat(CREDENTIAL_RESOLUTIONS).hasValue(1);
            assertThat(MDS_HTTP_CALLS).hasValue(0);
            assertThat(meterRegistry.get("mds.assistant.queries")
                .tags("capability", MdsCapabilityCatalog.EQUIPMENT_MASTER, "outcome", "denied")
                .counter()
                .count()).isEqualTo(1);
        }
    }

    private int postMcp(String user) throws Exception {
        var req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/mcp"))
            .header("Content-Type", "application/json");
        if (user != null) {
            req.header("X-Mcp-User", user);
        }
        return HttpClient.newHttpClient()
            .send(req.POST(HttpRequest.BodyPublishers.ofString("{}")).build(), HttpResponse.BodyHandlers.discarding())
            .statusCode();
    }

    private McpSyncClient connect(String user) {
        var transport = HttpClientStreamableHttpTransport.builder("http://127.0.0.1:" + port)
            .addHttpRequestCustomizer((request, method, uri, body, ctx) -> request.header("X-Mcp-User", user))
            .build();
        var client = McpClient.sync(transport).requestTimeout(Duration.ofSeconds(5)).build();
        try {
            client.initialize();
            return client;
        }
        catch (RuntimeException error) {
            client.close();
            throw error;
        }
    }

    private static void sendJson(com.sun.net.httpserver.HttpExchange exchange, int status, String payload)
            throws java.io.IOException {
        byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration(exclude = {
            org.springframework.boot.security.autoconfigure.SecurityAutoConfiguration.class,
            org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration.class,
            org.springframework.boot.security.autoconfigure.web.servlet.SecurityFilterAutoConfiguration.class,
            org.springframework.boot.security.autoconfigure.actuate.web.servlet.ManagementWebSecurityAutoConfiguration.class,
            org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration.class,
            org.springframework.boot.security.oauth2.server.resource.autoconfigure.OAuth2ResourceServerAutoConfiguration.class,
            org.springframework.boot.security.oauth2.client.autoconfigure.OAuth2ClientAutoConfiguration.class,
            org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration.class,
            org.springframework.ai.model.ollama.autoconfigure.OllamaChatAutoConfiguration.class,
            org.springframework.ai.model.ollama.autoconfigure.OllamaEmbeddingAutoConfiguration.class,
            org.springframework.ai.model.chat.client.autoconfigure.ChatClientAutoConfiguration.class,
            quick.start.boot.agentplatform.springai.config.AgentAutoConfiguration.class })
    @Import(MdsMcpConfiguration.class)
    static class McpOnlyApp {

        @Bean
        RestClient mdsClient(RestClient.Builder builder,
                @org.springframework.beans.factory.annotation.Value("${mds.base-url}") URI uri) {
            var httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
            var factory = new MdsDeadlineHttpRequestFactory(httpClient, Duration.ofSeconds(5));
            return builder.requestFactory(factory).baseUrl(uri.toString()).build();
        }

        @Bean
        MdsQueries mdsQueries(RestClient mdsClient) {
            return new MdsQueries(mdsClient, false, Duration.ofSeconds(5));
        }

        @Bean
        MdsCapabilityCatalog.Assembly mdsCapabilityAssembly(MdsQueries queries) {
            return MdsCapabilityCatalog.assemble(queries);
        }

        @Bean
        io.micrometer.core.instrument.simple.SimpleMeterRegistry meterRegistry() {
            return new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
        }

        @Bean
        MdsQueryMetrics mdsQueryMetrics(io.micrometer.core.instrument.simple.SimpleMeterRegistry registry,
                MdsCapabilityCatalog.Assembly assembly) {
            return new MicrometerMdsQueryMetrics(registry, assembly.metadata().capabilityIds());
        }

        @Bean
        McpRequestAuthenticator authenticator() {
            return request -> {
                Principal principal = request.getUserPrincipal();
                if (principal == null) {
                    throw new IllegalStateException("Authenticated MCP caller is required");
                }
                String subject = principal.getName();
                return () -> {
                    CREDENTIAL_RESOLUTIONS.incrementAndGet();
                    if ("expired".equals(subject)) {
                        return EXPIRING_CREDENTIAL.get();
                    }
                    return new BusinessCredentials(Map.of("Authorization", "Bearer mds-token-" + subject),
                            Instant.now().plusSeconds(60), Set.of("Authorization"));
                };
            };
        }

        @Bean
        Filter mcpAuthFilter() {
            return (request, response, chain) -> {
                var http = (HttpServletRequest) request;
                String user = http.getHeader("X-Mcp-User");
                if ("denied".equals(user)) {
                    ((HttpServletResponse) response).setStatus(403);
                    return;
                }
                if (!Set.of("alice", "bob", "expired").contains(user == null ? "" : user)) {
                    ((HttpServletResponse) response).setStatus(401);
                    return;
                }
                chain.doFilter(new HttpServletRequestWrapper(http) {
                    @Override
                    public Principal getUserPrincipal() {
                        return () -> user;
                    }
                }, response);
            };
        }

    }

}
