package quick.start.boot.agentplatform.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.json.jackson2.JacksonMcpJsonMapper;
import io.modelcontextprotocol.server.transport.WebMvcStatelessServerTransport;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthentication;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.client.RestClient;
import org.springframework.util.Assert;
import org.springframework.ai.mcp.server.autoconfigure.McpServerStatelessWebMvcAutoConfiguration;

/** 显式导入的可选边界；不扫描业务包，也不改变 Agent 执行层。 */
@AutoConfiguration(before = McpServerStatelessWebMvcAutoConfiguration.class)
@EnableConfigurationProperties(McpAdapterProperties.class)
public class McpAdapterConfiguration {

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
        decoder.setJwtValidator(jwtValidator(properties.issuer().toString(), properties.audience()));
        return decoder;
    }

    public static OAuth2TokenValidator<Jwt> jwtValidator(String issuer, String audience) {
        OAuth2TokenValidator<Jwt> required = jwt -> jwt.getAudience().contains(audience) && jwt.getSubject() != null
                && !jwt.getSubject().isBlank() && jwt.getExpiresAt() != null ? OAuth2TokenValidatorResult.success()
                        : OAuth2TokenValidatorResult
                            .failure(new OAuth2Error("invalid_token", "Required JWT claims missing or invalid", null));
        return new DelegatingOAuth2TokenValidator<>(JwtValidators.createDefaultWithIssuer(issuer), required);
    }

    @Bean
    SecurityFilterChain mcpSecurity(HttpSecurity http, McpAdapterProperties properties,
            @Value("${spring.ai.mcp.server.streamable-http.mcp-endpoint:/mcp}") String endpoint) throws Exception {
        http.csrf(csrf -> csrf.disable())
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
    WebMvcStatelessServerTransport webMvcStatelessServerTransport(ObjectMapper json,
            BusinessCredentialResolver resolver,
            @Value("${spring.ai.mcp.server.streamable-http.mcp-endpoint:/mcp}") String endpoint) {
        return WebMvcStatelessServerTransport.builder()
            .jsonMapper(new JacksonMcpJsonMapper(json))
            .messageEndpoint(endpoint)
            .contextExtractor(request -> {
                if (request.servletRequest().getUserPrincipal() instanceof Authentication authentication
                        && authentication.isAuthenticated()) {
                    return McpTransportContext.create(
                            Map.of(BusinessCredentials.CONTEXT_KEY, new BusinessDelegation(authentication, resolver)));
                }
                throw new IllegalStateException("Authenticated MCP principal is required");
            })
            .build();
    }

}
