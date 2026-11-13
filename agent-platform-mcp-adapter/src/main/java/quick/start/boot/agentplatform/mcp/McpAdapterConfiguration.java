package quick.start.boot.agentplatform.mcp;

import tools.jackson.databind.json.JsonMapper;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper;
import org.springframework.ai.mcp.server.webmvc.transport.WebMvcStatelessServerTransport;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.ai.mcp.server.webmvc.autoconfigure.McpServerStatelessWebMvcAutoConfiguration;

/** 显式导入的可选边界；认证桥接与工具执行解耦。 */
@AutoConfiguration(before = McpServerStatelessWebMvcAutoConfiguration.class)
@EnableConfigurationProperties(McpAdapterProperties.class)
@Import(McpSpringSecurityConfiguration.class)
public class McpAdapterConfiguration {

    public static OAuth2TokenValidator<Jwt> jwtValidator(String issuer, String audience) {
        OAuth2TokenValidator<Jwt> required = jwt -> jwt.getAudience().contains(audience) && jwt.getSubject() != null
                && !jwt.getSubject().isBlank() && jwt.getExpiresAt() != null ? OAuth2TokenValidatorResult.success()
                        : OAuth2TokenValidatorResult
                            .failure(new OAuth2Error("invalid_token", "Required JWT claims missing or invalid", null));
        return new DelegatingOAuth2TokenValidator<>(JwtValidators.createDefaultWithIssuer(issuer), required);
    }

    @Bean
    WebMvcStatelessServerTransport webMvcStatelessServerTransport(JsonMapper json,
            McpRequestAuthenticator authenticator,
            @Value("${spring.ai.mcp.server.streamable-http.mcp-endpoint:/mcp}") String endpoint) {
        return WebMvcStatelessServerTransport.builder()
            .jsonMapper(new JacksonMcpJsonMapper(json))
            .messageEndpoint(endpoint)
            .contextExtractor(request -> McpTransportContext.create(Map.of(BusinessCredentials.CONTEXT_KEY,
                    new BusinessDelegation(authenticator.authenticate(request.servletRequest())))))
            .build();
    }

}
