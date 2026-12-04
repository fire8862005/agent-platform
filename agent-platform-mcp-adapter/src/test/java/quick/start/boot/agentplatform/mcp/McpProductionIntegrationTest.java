package quick.start.boot.agentplatform.mcp;

import tools.jackson.databind.ObjectMapper;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.mock.http.client.MockClientHttpResponse;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;

/** 非 RuoYi 工具，真实签名 JWT + HTTP MCP；凭据服务使用协议替身。 */
@SpringBootTest(classes = McpProductionIntegrationTest.App.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = { "spring.ai.mcp.server.protocol=STATELESS", "spring.ai.mcp.server.type=SYNC",
                "agent.platform.mcp.adapter.mode=production", "agent.platform.mcp.adapter.resource=orders-api",
                "agent.platform.mcp.adapter.issuer=https://id.example",
                "agent.platform.mcp.adapter.audience=orders-mcp",
                "agent.platform.mcp.adapter.broker-uri=https://credentials.example/resolve",
                "agent.platform.mcp.adapter.broker-token=service-secret" })
class McpProductionIntegrationTest {

    static final KeyPair KEYS = keys();
    static final ObjectMapper JSON = new ObjectMapper();
    static final AtomicReference<String> FAULT = new AtomicReference<>("");
    static final AtomicInteger BROKER_CALLS = new AtomicInteger();
    static final AtomicReference<java.util.concurrent.CyclicBarrier> BARRIER = new AtomicReference<>();

    @LocalServerPort
    int port;

    @BeforeEach
    void reset() {
        FAULT.set("");
        BROKER_CALLS.set(0);
        BARRIER.set(null);
    }

    @Test
    void protectedResourceMetadataRemainsPublicAlongsideWebSecurity() throws Exception {
        for (String path : List.of("/.well-known/oauth-protected-resource",
                "/.well-known/oauth-protected-resource/mcp")) {
            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).GET().build();
            var response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(JSON.readTree(response.body()).path("resource").asString())
                .isEqualTo("http://127.0.0.1:" + port + path.replace("/.well-known/oauth-protected-resource", ""));
        }
        assertThat(BROKER_CALLS).hasValue(0);
    }

    @Test
    void businessSecurityChainCoexistsWithMcpAuthentication() throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/web-probe"))
            .header("Authorization", "Bearer invalid-for-mcp")
            .GET()
            .build();
        var response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).isEqualTo("web-ok");
        assertThat(BROKER_CALLS).hasValue(0);
        assertThat(status("invalid-for-mcp")).isEqualTo(401);
    }

    @Test
    void independentBusinessToolUsesOnlyVerifiedUsersDelegatedCredentials() throws Exception {
        try (var alice = connect(token("https://id.example", "orders-mcp", "alice", "mcp.invoke", 300));
                var bob = connect(token("https://id.example", "orders-mcp", "bob", "mcp.invoke", 300))) {
            var schema = alice.listTools().toString();
            assertThat(schema).doesNotContain("Authorization", "service-secret", "headers");
            assertThat(call(alice, Map.of("subject", "bob", "authorization", "Bearer forged")))
                .contains("business-alice")
                .doesNotContain("business-bob", "forged", "service-secret");
            assertThat(call(bob, Map.of())).contains("business-bob").doesNotContain("business-alice");
        }
    }

    @Test
    void invalidIssuerAudienceExpirySignatureAndMissingSubjectAreRejectedBeforeBroker() throws Exception {
        for (String jwt : java.util.List.of(token("https://wrong.example", "orders-mcp", "alice", "mcp.invoke", 300),
                token("https://id.example", "another-api", "alice", "mcp.invoke", 300),
                token("https://id.example", "orders-mcp", "alice", "mcp.invoke", -300),
                token("https://id.example", "orders-mcp", null, "mcp.invoke", 300),
                sign(keys(), "https://id.example", "orders-mcp", "alice", "mcp.invoke", 300), "local-mcp-token")) {
            assertThat(status(jwt)).isEqualTo(401);
        }
        assertThat(status(token("https://id.example", "orders-mcp", "alice", "other", 300))).isEqualTo(403);
        assertThat(BROKER_CALLS).hasValue(0);
    }

    @Test
    void concurrentProductionUsersKeepTheirOwnBusinessIdentity() throws Exception {
        try (var alice = connect(token("https://id.example", "orders-mcp", "alice", "mcp.invoke", 300));
                var bob = connect(token("https://id.example", "orders-mcp", "bob", "mcp.invoke", 300));
                var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            BARRIER.set(new java.util.concurrent.CyclicBarrier(2));
            var first = pool.submit(() -> call(alice, Map.of()));
            var second = pool.submit(() -> call(bob, Map.of()));
            assertThat(first.get(10, java.util.concurrent.TimeUnit.SECONDS)).contains("business-alice")
                .doesNotContain("business-bob");
            assertThat(second.get(10, java.util.concurrent.TimeUnit.SECONDS)).contains("business-bob")
                .doesNotContain("business-alice");
        }
        finally {
            BARRIER.set(null);
        }
    }

    @Test
    void missingExpiredWrongIdentityAndUnapprovedCredentialsNeverFallBack() throws Exception {
        for (String fault : java.util.List.of("unavailable", "subject", "issuer", "resource", "expired", "header")) {
            try (var client = connect(token("https://id.example", "orders-mcp", "alice", "mcp.invoke", 300))) {
                FAULT.set(fault);
                assertThatThrownBy(() -> call(client, Map.of())).isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("Business delegation unavailable or invalid")
                    .satisfies(
                            error -> assertThat(error.toString()).doesNotContain("service-secret", "business-alice"));
            }
            finally {
                FAULT.set("");
            }
        }
    }

    private String call(McpSyncClient client, Map<String, Object> meta) {
        var result = client
            .callTool(McpSchema.CallToolRequest.builder("order_owner").arguments(Map.of()).meta(meta).build());
        if (Boolean.TRUE.equals(result.isError())) {
            throw new IllegalStateException(result.toString());
        }
        return result.toString();
    }

    private McpSyncClient connect(String jwt) {
        var transport = HttpClientStreamableHttpTransport.builder("http://127.0.0.1:" + port)
            .addHttpRequestCustomizer(
                    (request, method, uri, body, context) -> request.header("Authorization", "Bearer " + jwt))
            .build();
        var client = McpClient.sync(transport).requestTimeout(Duration.ofSeconds(5)).build();
        client.initialize();
        return client;
    }

    private int status(String jwt) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/mcp"))
            .header("Authorization", "Bearer " + jwt)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString("{}"))
            .build();
        return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    static KeyPair keys() {
        try {
            var generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        }
        catch (Exception error) {
            throw new IllegalStateException(error);
        }
    }

    static String token(String issuer, String audience, String subject, String scope, int seconds) throws Exception {
        return sign(KEYS, issuer, audience, subject, scope, seconds);
    }

    static String sign(KeyPair keys, String issuer, String audience, String subject, String scope, int seconds)
            throws Exception {
        var claims = new JWTClaimsSet.Builder().issuer(issuer)
            .audience(audience)
            .subject(subject)
            .claim("scope", scope)
            .issueTime(Date.from(Instant.now().minusSeconds(600)))
            .expirationTime(Date.from(Instant.now().plusSeconds(seconds)))
            .build();
        var signed = new SignedJWT(new JWSHeader(JWSAlgorithm.RS256), claims);
        signed.sign(new RSASSASigner(keys.getPrivate()));
        return signed.serialize();
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @ImportAutoConfiguration(McpAdapterConfiguration.class)
    static class App {

        @Bean
        SecurityFilterChain businessSecurity(HttpSecurity http) {
            http.authorizeHttpRequests(
                    requests -> requests.requestMatchers("/web-probe").permitAll().anyRequest().denyAll());
            return http.build();
        }

        @Bean
        WebProbe webProbe() {
            return new WebProbe();
        }

        @Bean
        JwtDecoder jwtDecoder() {
            var decoder = NimbusJwtDecoder.withPublicKey((RSAPublicKey) KEYS.getPublic()).build();
            decoder.setJwtValidator(McpAdapterConfiguration.jwtValidator("https://id.example", "orders-mcp"));
            return decoder;
        }

        @Bean
        BusinessCredentialResolver resolver() {
            var builder = RestClient.builder()
                .baseUrl("https://credentials.example/resolve")
                .defaultHeaders(headers -> headers.setBearerAuth("service-secret"));
            var server = MockRestServiceServer.bindTo(builder).build();
            server.expect(ExpectedCount.manyTimes(), requestTo("https://credentials.example/resolve"))
                .andExpect(header("Authorization", "Bearer service-secret"))
                .andRespond(request -> {
                    BROKER_CALLS.incrementAndGet();
                    var body = JSON.readTree(((MockClientHttpRequest) request).getBodyAsString());
                    assertThat(body.size()).isEqualTo(3);
                    assertThat(body.path("issuer").asString()).isEqualTo("https://id.example");
                    assertThat(body.path("resource").asString()).isEqualTo("orders-api");
                    if ("unavailable".equals(FAULT.get())) {
                        return new MockClientHttpResponse(new byte[0], HttpStatus.SERVICE_UNAVAILABLE);
                    }
                    var response = JSON.createObjectNode()
                        .put("issuer", body.path("issuer").asString())
                        .put("subject", body.path("subject").asString())
                        .put("resource", "orders-api")
                        .put("expiresAt",
                                Instant.now().plusSeconds("expired".equals(FAULT.get()) ? -1 : 60).toString());
                    response.putObject("headers")
                        .put("header".equals(FAULT.get()) ? "Host" : "Authorization",
                                "Bearer business-" + body.path("subject").asString());
                    if (Set.of("issuer", "subject", "resource").contains(FAULT.get())) {
                        response.put(FAULT.get(), "wrong");
                    }
                    var reply = new MockClientHttpResponse(JSON.writeValueAsBytes(response), HttpStatus.OK);
                    reply.getHeaders().setContentType(MediaType.APPLICATION_JSON);
                    return reply;
                });
            return new HttpBusinessCredentialResolver(builder.build(), "orders-api", Set.of("Authorization"));
        }

        @Bean
        ToolCallbackProvider tools() {
            return MethodToolCallbackProvider.builder().toolObjects(new Orders()).build();
        }

    }

    @RestController
    static class WebProbe {

        @GetMapping("/web-probe")
        String probe() {
            return "web-ok";
        }

    }

    public static class Orders {

        @Tool(name = "order_owner", description = "Return the authorized order owner; read only")
        public String owner(ToolContext context) {
            var headers = new HttpHeaders();
            BusinessCredentials.from(context).applyTo(headers);
            if (BARRIER.get() != null) {
                try {
                    BARRIER.get().await(5, java.util.concurrent.TimeUnit.SECONDS);
                }
                catch (Exception error) {
                    throw new IllegalStateException("Concurrent calls did not overlap", error);
                }
            }
            // 仅测试工具返回假凭据以断言身份，生产工具不得返回认证头。
            return headers.getFirst("Authorization");
        }

    }

}
