package quick.start.boot.agentplatform.mcp;

import io.modelcontextprotocol.common.McpTransportContext;
import java.net.URI;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import static org.assertj.core.api.Assertions.*;

class McpAuthenticationBoundaryTest {

    private final WebApplicationContextRunner custom = new WebApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(JacksonAutoConfiguration.class, McpAdapterConfiguration.class))
        .withPropertyValues("agent.platform.mcp.adapter.mode=custom", "agent.platform.mcp.adapter.resource=orders-api");

    @Test
    void customAuthenticationNeedsNoJwtBrokerOrLocalFileConfiguration() {
        custom.withBean(McpRequestAuthenticator.class, () -> request -> McpAuthenticationBoundaryTest::credentials)
            .run(context -> {
                assertThat(context).hasNotFailed()
                    .hasSingleBean(McpRequestAuthenticator.class)
                    .hasSingleBean(
                            org.springframework.ai.mcp.server.webmvc.transport.WebMvcStatelessServerTransport.class)
                    .doesNotHaveBean(McpSpringSecurityConfiguration.class)
                    .doesNotHaveBean(org.springframework.security.web.SecurityFilterChain.class)
                    .doesNotHaveBean(BusinessCredentialResolver.class)
                    .doesNotHaveBean(LocalDelegationStore.class);
            });
    }

    @Test
    void customModeWithoutAuthenticatorFailsWithAnActionableMessage() {
        custom.run(context -> assertThat(context).hasFailed()
            .getFailure()
            .hasRootCauseMessage("Custom MCP authentication requires a McpRequestAuthenticator bean"));
    }

    @Test
    void defaultBridgeRejectsUnverifiedPrincipalAndDefersCredentials() {
        var properties = new McpAdapterProperties(McpAdapterProperties.Mode.PRODUCTION, "orders-api",
                Set.of("Authorization"), null, URI.create("https://id.example"), "orders-mcp", null, null);
        var resolved = new AtomicInteger();
        var bridge = new McpSpringSecurityConfiguration(properties).mcpRequestAuthenticator(authentication -> {
            assertThat(authentication.getName()).isEqualTo("alice");
            resolved.incrementAndGet();
            return credentials();
        });
        var request = new MockHttpServletRequest();
        assertThatThrownBy(() -> bridge.authenticate(request)).hasMessage("Authenticated MCP principal is required");
        request.setUserPrincipal(() -> "alice");
        assertThatThrownBy(() -> bridge.authenticate(request)).hasMessage("Authenticated MCP principal is required");
        request.setUserPrincipal(UsernamePasswordAuthenticationToken.unauthenticated("alice", "private"));
        assertThatThrownBy(() -> bridge.authenticate(request)).hasMessage("Authenticated MCP principal is required");
        request.setUserPrincipal(
                UsernamePasswordAuthenticationToken.authenticated("alice", "private", java.util.List.of()));
        var delegated = bridge.authenticate(request);
        assertThat(resolved).hasValue(0);
        request.setUserPrincipal(() -> "bob");
        assertThat(delegated.get().headers()).containsEntry("Authorization", "Bearer private");
        assertThat(resolved).hasValue(1);
    }

    @Test
    void delegationIsLazyRedactedAndRejectsMissingSupplierOrCredentials() throws Exception {
        assertThatThrownBy(() -> new BusinessDelegation(null)).isInstanceOf(NullPointerException.class)
            .hasMessage("Authenticated MCP credential supplier is required");
        var resolved = new AtomicInteger();
        var delegation = new BusinessDelegation(() -> {
            resolved.incrementAndGet();
            return credentials();
        });
        var tool = new ToolContext(
                Map.of("exchange", McpTransportContext.create(Map.of(BusinessCredentials.CONTEXT_KEY, delegation))));
        assertThat(delegation.toString()).isEqualTo("BusinessDelegation[REDACTED]");
        assertThat(resolved).hasValue(0);
        try (var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            assertThat(pool.submit(() -> BusinessCredentials.from(tool)).get().headers()).containsEntry("Authorization",
                    "Bearer private");
        }
        assertThat(resolved).hasValue(1);
        var missing = new ToolContext(Map.of("exchange", McpTransportContext
            .create(Map.of(BusinessCredentials.CONTEXT_KEY, new BusinessDelegation(() -> null)))));
        assertThatThrownBy(() -> BusinessCredentials.from(missing)).isInstanceOf(NullPointerException.class)
            .hasMessage("Business credential supplier returned null");
    }

    @Test
    void localResolverKeepsVerifiedCredentialBindingAndRejectsOtherAuthentication() {
        var properties = new McpAdapterProperties(McpAdapterProperties.Mode.LOCAL, "orders-api",
                Set.of("Authorization"), java.nio.file.Path.of("unused"), null, null, null, null);
        var resolver = new McpSpringSecurityConfiguration(properties).businessCredentialResolver(properties);
        var credentials = credentials();
        var auth = localAuthentication(Map.of(BusinessCredentials.CONTEXT_KEY, credentials));
        assertThat(resolver.resolve(auth)).isSameAs(credentials);
        auth.setAuthenticated(false);
        for (var invalid : java.util.Arrays.asList(null, auth, localAuthentication(Map.of("other", "value")),
                UsernamePasswordAuthenticationToken.authenticated("alice", "private", java.util.List.of()))) {
            assertThatThrownBy(() -> resolver.resolve(invalid))
                .hasMessage("Authenticated local delegation is required");
        }
    }

    private static org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthentication localAuthentication(
            Map<String, Object> attributes) {
        return new org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthentication(
                new org.springframework.security.oauth2.core.DefaultOAuth2AuthenticatedPrincipal("alice", attributes,
                        java.util.List.of()),
                new org.springframework.security.oauth2.core.OAuth2AccessToken(
                        org.springframework.security.oauth2.core.OAuth2AccessToken.TokenType.BEARER, "private-token",
                        Instant.now(), Instant.now().plusSeconds(60)),
                java.util.List.of());
    }

    private static BusinessCredentials credentials() {
        return new BusinessCredentials(Map.of("Authorization", "Bearer private"), Instant.now().plusSeconds(60),
                Set.of("Authorization"));
    }

}
