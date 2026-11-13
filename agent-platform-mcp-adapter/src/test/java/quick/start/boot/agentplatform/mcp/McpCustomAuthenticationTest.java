package quick.start.boot.agentplatform.mcp;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema;
import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.Principal;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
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
import static org.assertj.core.api.Assertions.*;

/** 原生 Servlet Principal 模拟已有认证框架；不把它包装成 Spring Authentication。 */
@SpringBootTest(classes = McpCustomAuthenticationTest.App.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = { "spring.ai.mcp.server.protocol=STATELESS", "spring.ai.mcp.server.type=SYNC",
                "agent.platform.mcp.adapter.mode=custom", "agent.platform.mcp.adapter.resource=orders-api" })
class McpCustomAuthenticationTest {

    private static final AtomicInteger RESOLVED = new AtomicInteger();

    private static final Set<String> REVOKED = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private static volatile java.util.concurrent.CyclicBarrier barrier;

    @org.springframework.beans.factory.annotation.Autowired
    org.springframework.context.ApplicationContext application;

    @LocalServerPort
    int port;

    @BeforeEach
    void reset() {
        RESOLVED.set(0);
        REVOKED.clear();
        barrier = null;
    }

    @Test
    void nativePrincipalCanUseTheExistingDelegationWithoutSpringAuthentication() {
        assertThat(application.getBeansOfType(org.springframework.security.web.SecurityFilterChain.class)).isEmpty();
        assertThat(application.getBeansOfType(org.springframework.security.oauth2.jwt.JwtDecoder.class)).isEmpty();
        assertThat(application.getBeansOfType(BusinessCredentialResolver.class)).isEmpty();
        assertThat(application.getBeansOfType(LocalDelegationStore.class)).isEmpty();
        try (var alice = connect("alice")) {
            assertThat(alice.listTools().toString()).doesNotContain("Authorization", "credentials");
            assertThat(RESOLVED).hasValue(0);
            var result = alice.callTool(McpSchema.CallToolRequest.builder("order_owner")
                .arguments(Map.of())
                .meta(Map.of("subject", "bob", "Authorization", "forged"))
                .build());
            assertThat(result.isError()).isFalse();
            assertThat(result.content().toString()).contains("alice").doesNotContain("bob", "forged");
            assertThat(RESOLVED).hasValue(1);
        }
    }

    @Test
    void parallelUsersKeepTheirOwnIdentityAndCredentials() throws Exception {
        try (var alice = connect("alice");
                var bob = connect("bob");
                var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            barrier = new java.util.concurrent.CyclicBarrier(2);
            var first = pool.submit(
                    () -> alice.callTool(McpSchema.CallToolRequest.builder("order_owner").arguments(Map.of()).build()));
            var second = pool.submit(
                    () -> bob.callTool(McpSchema.CallToolRequest.builder("order_owner").arguments(Map.of()).build()));
            assertThat(first.get(5, java.util.concurrent.TimeUnit.SECONDS).content().toString()).contains("alice")
                .doesNotContain("bob");
            assertThat(second.get(5, java.util.concurrent.TimeUnit.SECONDS).content().toString()).contains("bob")
                .doesNotContain("alice");
            assertThat(RESOLVED).hasValue(2);
        }
        finally {
            barrier = null;
        }
    }

    @Test
    void missingInvalidExpiredAndDeniedSessionsNeverResolveBusinessCredentials() throws Exception {
        for (String session : java.util.Arrays.asList(null, "unknown", "expired", "denied")) {
            assertThat(status(session)).isEqualTo("denied".equals(session) ? 403 : 401);
        }
        assertThat(RESOLVED).hasValue(0);
    }

    @Test
    void revocationIsCheckedOnTheNextHttpRequest() throws Exception {
        try (var alice = connect("alice")) {
            REVOKED.add("alice");
            assertThat(status("alice")).isEqualTo(401);
            assertThatThrownBy(alice::listTools).isInstanceOf(RuntimeException.class);
            assertThat(RESOLVED).hasValue(0);
        }
    }

    private int status(String session) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/mcp"))
            .header("Content-Type", "application/json");
        if (session != null) {
            request.header("X-Test-Session", session);
        }
        return HttpClient.newHttpClient()
            .send(request.POST(HttpRequest.BodyPublishers.ofString("{}")).build(),
                    HttpResponse.BodyHandlers.discarding())
            .statusCode();
    }

    private McpSyncClient connect(String session) {
        var transport = HttpClientStreamableHttpTransport.builder("http://127.0.0.1:" + port)
            .addHttpRequestCustomizer(
                    (request, method, uri, body, context) -> request.header("X-Test-Session", session))
            .build();
        var client = McpClient.sync(transport).requestTimeout(Duration.ofSeconds(3)).build();
        try {
            client.initialize();
            return client;
        }
        catch (RuntimeException error) {
            client.close();
            throw error;
        }
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration(exclude = {
            org.springframework.boot.security.autoconfigure.SecurityAutoConfiguration.class,
            org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration.class,
            org.springframework.boot.security.autoconfigure.web.servlet.SecurityFilterAutoConfiguration.class,
            org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration.class,
            org.springframework.boot.security.oauth2.server.resource.autoconfigure.OAuth2ResourceServerAutoConfiguration.class })
    @ImportAutoConfiguration(McpAdapterConfiguration.class)
    static class App {

        @Bean
        McpRequestAuthenticator authenticator() {
            return request -> {
                Principal principal = request.getUserPrincipal();
                if (principal == null) {
                    throw new IllegalStateException("Native authentication is required");
                }
                String subject = principal.getName();
                return () -> credentials(subject);
            };
        }

        @Bean
        Filter nativeAuthentication() {
            return (request, response, chain) -> {
                var http = (HttpServletRequest) request;
                String session = http.getHeader("X-Test-Session");
                if ("denied".equals(session)) {
                    ((HttpServletResponse) response).setStatus(403);
                    return;
                }
                if (!Set.of("alice", "bob").contains(session == null ? "" : session) || REVOKED.contains(session)) {
                    ((HttpServletResponse) response).setStatus(401);
                    return;
                }
                chain.doFilter(new HttpServletRequestWrapper(http) {
                    @Override
                    public Principal getUserPrincipal() {
                        return () -> session;
                    }
                }, response);
            };
        }

        @Bean
        ToolCallbackProvider tools() {
            return MethodToolCallbackProvider.builder().toolObjects(new Orders()).build();
        }

    }

    private static BusinessCredentials credentials(String subject) {
        RESOLVED.incrementAndGet();
        return new BusinessCredentials(Map.of("Authorization", "Bearer business-" + subject),
                Instant.now().plusSeconds(60), Set.of("Authorization"));
    }

    public static class Orders {

        @Tool(name = "order_owner", description = "Return authorized owner")
        public String owner(ToolContext context) {
            String authorization = BusinessCredentials.from(context).headers().get("Authorization");
            if (barrier != null) {
                try {
                    barrier.await(3, java.util.concurrent.TimeUnit.SECONDS);
                }
                catch (Exception error) {
                    throw new IllegalStateException("Calls did not overlap", error);
                }
            }
            return authorization.substring("Bearer business-".length());
        }

    }

}
