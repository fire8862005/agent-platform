package quick.start.boot.agentplatform.mcp;

import tools.jackson.databind.ObjectMapper;
import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthentication;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.client.RestClient;
import org.springframework.util.Assert;

import org.springframework.context.annotation.Configuration;

/** 默认认证与凭据实现；业务提供请求认证器时整组退让。 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnMissingBean(McpRequestAuthenticator.class)
class McpSpringSecurityConfiguration {

    McpSpringSecurityConfiguration(McpAdapterProperties properties) {
        Assert.isTrue(properties.mode() != McpAdapterProperties.Mode.CUSTOM,
                "Custom MCP authentication requires a McpRequestAuthenticator bean");
    }

    @Bean
    @ConditionalOnProperty(prefix = "agent.platform.mcp.adapter", name = "mode", havingValue = "local")
    LocalDelegationStore localDelegationStore(McpAdapterProperties properties, ObjectMapper json) {
        return new LocalDelegationStore(properties.delegationsFile(), json, properties.resource(),
                properties.allowedHeaders());
    }

    @Bean
    @ConditionalOnMissingBean(BusinessCredentialResolver.class)
    BusinessCredentialResolver businessCredentialResolver(McpAdapterProperties properties) {
        if (properties.mode() == McpAdapterProperties.Mode.LOCAL) {
            return authentication -> {
                if (authentication instanceof BearerTokenAuthentication bearer && bearer.isAuthenticated()
                        && bearer.getTokenAttributes()
                            .get(BusinessCredentials.CONTEXT_KEY) instanceof BusinessCredentials credentials) {
                    return credentials;
                }
                throw new IllegalStateException("Authenticated local delegation is required");
            };
        }
        McpAdapterProperties.requireHttps(properties.brokerUri());
        Assert.hasText(properties.brokerToken(), "Credential broker service token is required");
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build());
        factory.setReadTimeout(Duration.ofSeconds(5));
        var client = RestClient.builder()
            .requestFactory(factory)
            .baseUrl(properties.brokerUri().toString())
            .defaultHeaders(headers -> headers.setBearerAuth(properties.brokerToken()))
            .build();
        return new HttpBusinessCredentialResolver(client, properties.resource(), properties.allowedHeaders());
    }

    @Bean
    @ConditionalOnMissingBean(JwtDecoder.class)
    @ConditionalOnProperty(prefix = "agent.platform.mcp.adapter", name = "mode", havingValue = "production")
    JwtDecoder jwtDecoder(McpAdapterProperties properties) {
        NimbusJwtDecoder decoder = JwtDecoders.fromIssuerLocation(properties.issuer().toString());
        decoder.setJwtValidator(
                McpAdapterConfiguration.jwtValidator(properties.issuer().toString(), properties.audience()));
        return decoder;
    }

    @Bean
    @Order(Ordered.HIGHEST_PRECEDENCE)
    SecurityFilterChain mcpSecurity(HttpSecurity http, McpAdapterProperties properties,
            @Value("${spring.ai.mcp.server.streamable-http.mcp-endpoint:/mcp}") String endpoint) throws Exception {
        http.securityMatcher(endpoint, "/.well-known/oauth-protected-resource",
                "/.well-known/oauth-protected-resource" + endpoint)
            .csrf(csrf -> csrf.disable())
            .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(requests -> requests.requestMatchers(endpoint)
                .hasAuthority("SCOPE_mcp.invoke")
                .anyRequest()
                .denyAll())
            .oauth2ResourceServer(server -> {
                if (properties.mode() == McpAdapterProperties.Mode.LOCAL) {
                    server.opaqueToken(Customizer.withDefaults());
                }
                else {
                    server.jwt(Customizer.withDefaults());
                }
            });
        return http.build();
    }

    @Bean
    McpRequestAuthenticator mcpRequestAuthenticator(BusinessCredentialResolver resolver) {
        return request -> {
            if (request.getUserPrincipal() instanceof Authentication authentication
                    && authentication.isAuthenticated()) {
                return () -> resolver.resolve(authentication);
            }
            throw new IllegalStateException("Authenticated MCP principal is required");
        };
    }

}
